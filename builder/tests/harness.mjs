// Builder acceptance harness.
//
// Runs inside the builder image (it needs node + npm + tar, exactly what the real
// service uses) and drives POST /build over HTTP, so it exercises the same code
// path the backend will use: archive → install → build → pack → response.
//
//   node /tests/harness.mjs
//
// Fixtures are generated on the fly and have no external dependencies: the cases
// are about the build pipeline, not about the registry. One case pins the two
// packing rules the decision layer relies on — `node_modules` and the lockfile
// must not appear in the artifact, otherwise "lockfile = source tree" stops
// holding and already-built packages start being rebuilt.

import { spawn } from 'node:child_process';
import fs from 'node:fs/promises';
import path from 'node:path';
import http from 'node:http';

const WORK = process.env.DSHHUB_BUILDER_WORK_DIR || '/work';
const PORT = Number(process.env.HARNESS_PORT || 18090);

let failures = 0;

const cases = [
  ['builds a source tree and packs only the declared files', normalBuild],
  ['rejects a package without a build script', missingBuildScript],
  ['reports a non-zero build script', failingBuild],
  ['refuses pnpm projects', pnpmProject],
  ['kills a build that exceeds the budget', timeoutBuild],
  ['refuses output above the limit', oversizedOutput],
  ['builds a repository with hundreds of files', manyFiles],
  ['refuses an archive whose listing cannot be read in full', listingTooLarge],
  ['builds a script that stages through the OS temp dir', osTempDir],
];

const server = await startServer(PORT, {});
try {
  for (const [name, run] of cases) {
    try {
      await run();
      console.log(`  ok    ${name}`);
    } catch (failure) {
      failures += 1;
      console.log(`  FAIL  ${name}\n        ${failure.message}`);
    }
  }
} finally {
  await stopServer(server);
}

process.exit(failures === 0 ? 0 : 1);

async function normalBuild() {
  const archive = await makePackage({
    manifest: manifest({ build: 'node build.mjs' }),
    lockfile: true,
    files: {
      'build.mjs': [
        "import fs from 'node:fs';",
        "fs.mkdirSync('lib', { recursive: true });",
        // A real install creates node_modules; the artifact must not carry it.
        "fs.mkdirSync('node_modules/junk', { recursive: true });",
        "fs.writeFileSync('node_modules/junk/index.js', 'module.exports = 1;');",
        "fs.writeFileSync('lib/index.js', 'export const ok = true;');",
      ].join('\n'),
      'src/index.ts': 'export const ok: boolean = true;',
    },
  });

  const response = await build(archive);
  assert(response.status === 200, `expected 200, got ${response.status}: ${response.body}`);
  assert(response.headers['x-dshhub-package-manager'] === 'npm', 'package manager header missing');

  const entries = await listEntries(response.body, 'artifact.tgz');
  assert(entries.includes('package/lib/index.js'), 'built entry missing from the artifact');
  assert(entries.includes('package/package.json'), 'manifest missing from the artifact');
  assert(!entries.some((entry) => entry.includes('node_modules')), 'node_modules leaked into the artifact');
  assert(!entries.some((entry) => entry.endsWith('package-lock.json')),
    'lockfile leaked into the artifact — the "lockfile = source tree" rule no longer holds');
  assert(!entries.some((entry) => entry.includes('/src/')), 'source files leaked into the artifact');
}

async function missingBuildScript() {
  const archive = await makePackage({
    manifest: manifest({}),
    lockfile: true,
    files: { 'lib/index.js': 'export const ok = true;' },
  });

  const response = await build(archive);
  assert(response.status === 400, `expected 400, got ${response.status}`);
  assert(response.json.code === 'build_script_missing', `unexpected code ${response.json.code}`);
}

async function failingBuild() {
  const archive = await makePackage({
    manifest: manifest({ build: 'node -e "process.exit(2)"' }),
    lockfile: true,
    files: { 'src/index.ts': 'export const ok = true;' },
  });

  const response = await build(archive);
  assert(response.status === 422, `expected 422, got ${response.status}`);
  assert(response.json.code === 'build_failed', `unexpected code ${response.json.code}`);
  assert(!/\/work\/build-/.test(response.json.log || ''), 'build log leaks the container work dir');
}

async function pnpmProject() {
  const archive = await makePackage({
    manifest: manifest({ build: 'node build.mjs' }),
    lockfile: false,
    files: {
      'pnpm-lock.yaml': 'lockfileVersion: 9.0\n',
      'build.mjs': 'console.log("never reached");',
    },
  });

  const response = await build(archive);
  assert(response.status === 400, `expected 400, got ${response.status}`);
  assert(response.json.code === 'unsupported_package_manager', `unexpected code ${response.json.code}`);
}

async function timeoutBuild() {
  const limited = await startServer(PORT + 1, { DSHHUB_BUILDER_BUILD_TIMEOUT_SECONDS: '3' });
  try {
    const archive = await makePackage({
      manifest: manifest({ build: 'node -e "setTimeout(() => {}, 30000)"' }),
      lockfile: true,
      files: { 'src/index.ts': 'export const ok = true;' },
    });

    const response = await build(archive, PORT + 1, { timeoutMs: 20_000 });
    assert(response.status === 504, `expected 504, got ${response.status}`);
    assert(response.json.code === 'build_timeout', `unexpected code ${response.json.code}`);
  } finally {
    await stopServer(limited);
  }
}

async function oversizedOutput() {
  const limited = await startServer(PORT + 2, { DSHHUB_BUILDER_MAX_OUTPUT_BYTES: '2048' });
  try {
    const archive = await makePackage({
      manifest: manifest({ build: 'node build.mjs' }),
      lockfile: true,
      files: {
        'build.mjs': [
          "import fs from 'node:fs';",
          "import crypto from 'node:crypto';",
          "fs.mkdirSync('lib', { recursive: true });",
          // Random bytes: a repeated character gzips down to nothing and would
          // pass the byte limit while the real artifact does not.
          "fs.writeFileSync('lib/index.js', crypto.randomBytes(65536));",
        ].join('\n'),
        'src/index.ts': 'export const ok = true;',
      },
    });

    const response = await build(archive, PORT + 2);
    assert(response.status === 413, `expected 413, got ${response.status}`);
    assert(response.json.code === 'output_too_large', `unexpected code ${response.json.code}`);
  } finally {
    await stopServer(limited);
  }
}

/**
 * A real repository has hundreds of files, so `tar -tzf` output is far longer than
 * the tail kept for build logs. While both shared one buffer, the clipped listing
 * began mid entry name, the wrapper detection read that half name as a top-level
 * file, extraction ran with strip=0 and the install step then looked for
 * `package.json` in the wrong directory.
 */
async function manyFiles() {
  const files = { 'src/index.ts': 'export const ok: boolean = true;' };
  for (let index = 0; index < 400; index += 1) {
    const suffix = String(index).padStart(3, '0');
    files[`src/generated/feature-${suffix}-with-a-deliberately-long-name.ts`]
      = 'export const generated: boolean = true;';
  }

  const archive = await makePackage({
    manifest: manifest({ build: 'node build.mjs' }),
    lockfile: true,
    files: {
      ...files,
      'build.mjs': [
        "import fs from 'node:fs';",
        "fs.mkdirSync('lib', { recursive: true });",
        "fs.writeFileSync('lib/index.js', 'export const ok = true;');",
      ].join('\n'),
    },
  });

  const response = await build(archive);
  assert(response.status === 200, `expected 200, got ${response.status}: ${response.body}`);
  assert(response.headers['x-dshhub-package-manager'] === 'npm', 'package manager header missing');

  const entries = await listEntries(response.body, 'artifact.tgz');
  assert(entries.includes('package/lib/index.js'), 'built entry missing from the artifact');
  assert(!entries.some((entry) => entry.startsWith('package/package/')),
    'the archive wrapper was not stripped — the listing was misread');
}

/** The listing is data: if it cannot be read whole, refuse instead of guessing. */
async function listingTooLarge() {
  // 40 bytes of listing is smaller than the fixture's four entries, so the guard is
  // guaranteed to fire regardless of how the paths are ordered.
  const limited = await startServer(PORT + 3, { DSHHUB_BUILDER_MAX_LISTING_BYTES: '40' });
  try {
    const archive = await makePackage({
      manifest: manifest({ build: 'node build.mjs' }),
      lockfile: true,
      files: {
        'build.mjs': "console.log('never reached');",
        'src/index.ts': 'export const ok = true;',
      },
    });

    const response = await build(archive, PORT + 3);
    assert(response.status === 413, `expected 413, got ${response.status}`);
    assert(response.json.code === 'too_many_entries', `unexpected code ${response.json.code}`);
  } finally {
    await stopServer(limited);
  }
}

/**
 * Bundlers and type checkers stage through `os.tmpdir()`. The image runs with a
 * read-only rootfs, so unless TMPDIR points inside the per-request dir any ordinary
 * build script dies with EROFS — which is what a real plugin did.
 */
async function osTempDir() {
  const archive = await makePackage({
    manifest: manifest({ build: 'node build.mjs' }),
    lockfile: true,
    files: {
      'build.mjs': [
        "import fs from 'node:fs';",
        "import os from 'node:os';",
        "import path from 'node:path';",
        "const staging = fs.mkdtempSync(path.join(os.tmpdir(), 'probe-'));",
        "fs.writeFileSync(path.join(staging, 'out.js'), 'export const ok = true;');",
        "fs.mkdirSync('lib', { recursive: true });",
        "fs.copyFileSync(path.join(staging, 'out.js'), 'lib/index.js');",
      ].join('\n'),
      'src/index.ts': 'export const ok = true;',
    },
  });

  const response = await build(archive);
  assert(response.status === 200, `expected 200, got ${response.status}: ${response.body}`);
  const entries = await listEntries(response.body, 'artifact.tgz');
  assert(entries.includes('package/lib/index.js'), 'built entry missing from the artifact');
}

// ---------------------------------------------------------------- fixtures

function manifest(scripts) {
  return {
    name: 'fixture',
    version: '1.0.0',
    main: 'lib/index.js',
    files: ['lib', 'README.md'],
    scripts,
  };
}

/** Build a normalized-looking source tarball: `package/...` entries, sorted, mtime 0. */
async function makePackage({ manifest: json, lockfile, files }) {
  const root = await fs.mkdtemp(path.join(WORK, 'fixture-'));
  const pkg = path.join(root, 'package');
  await fs.mkdir(pkg, { recursive: true });

  const contents = {
    'package.json': `${JSON.stringify(json, null, 2)}\n`,
    ...(lockfile
      ? {
        'package-lock.json': `${JSON.stringify({
          name: json.name,
          version: json.version,
          lockfileVersion: 3,
          requires: true,
          packages: { '': { name: json.name, version: json.version } },
        }, null, 2)}\n`,
      }
      : {}),
    ...files,
  };
  for (const [name, body] of Object.entries(contents)) {
    const target = path.join(pkg, name);
    await fs.mkdir(path.dirname(target), { recursive: true });
    await fs.writeFile(target, body);
  }

  const archive = path.join(root, 'source.tgz');
  await exec('tar', ['--sort=name', '--mtime=@0', '--owner=0', '--group=0', '--numeric-owner',
    '-czf', archive, '-C', root, 'package']);
  return archive;
}

async function listEntries(tarballBytes, name) {
  const probe = path.join(WORK, `probe-${Date.now()}`, name);
  await fs.mkdir(path.dirname(probe), { recursive: true });
  await fs.writeFile(probe, tarballBytes);
  const { stdout } = await exec('tar', ['-tzf', probe]);
  await fs.rm(path.dirname(probe), { recursive: true, force: true });
  return stdout.split('\n').map((line) => line.trim()).filter(Boolean);
}

// ---------------------------------------------------------------- transport

async function build(archive, port = PORT, options = {}) {
  const body = await fs.readFile(archive);
  const headers = {
    'Content-Type': 'application/gzip',
    'Content-Length': String(body.length),
    'X-Dshhub-Version-Id': '1',
    'X-Dshhub-Package-Name': 'fixture',
    'X-Dshhub-Package-Version': '1.0.0',
  };

  const response = await httpRequest({
    port,
    method: 'POST',
    path: '/build',
    headers,
    body,
    timeoutMs: options.timeoutMs || 120_000,
  });

  const result = {
    status: response.status,
    headers: response.headers,
    body: response.body,
    json: {},
  };
  if ((response.headers['content-type'] || '').includes('application/json')) {
    result.json = JSON.parse(response.body.toString('utf8'));
  }
  return result;
}

function httpRequest({ port, method, path: requestPath, headers, body, timeoutMs }) {
  return new Promise((resolve, reject) => {
    const request = http.request({ host: '127.0.0.1', port, method, path: requestPath, headers }, (response) => {
      const chunks = [];
      response.on('data', (chunk) => chunks.push(chunk));
      response.on('end', () => resolve({
        status: response.statusCode,
        headers: response.headers,
        body: Buffer.concat(chunks),
      }));
    });
    request.setTimeout(timeoutMs, () => {
      request.destroy(new Error('request timed out'));
    });
    request.on('error', reject);
    if (body) {
      request.write(body);
    }
    request.end();
  });
}

async function startServer(port, env) {
  const child = spawn('node', ['/app/server.mjs'], {
    env: { ...process.env, PORT: String(port), DSHHUB_BUILDER_WORK_DIR: WORK, ...env },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  child.stdout.on('data', () => {});
  child.stderr.on('data', (chunk) => process.stderr.write(chunk));

  for (let attempt = 0; attempt < 60; attempt += 1) {
    await new Promise((resolve) => setTimeout(resolve, 100));
    try {
      const response = await httpRequest({ port, method: 'GET', path: '/health', headers: {}, timeoutMs: 1000 });
      if (response.status === 200 || response.status === 503) {
        return child;
      }
    } catch {
      // not up yet
    }
  }
  child.kill('SIGKILL');
  throw new Error(`builder did not start on port ${port}`);
}

function stopServer(child) {
  return new Promise((resolve) => {
    child.once('exit', resolve);
    child.kill('SIGTERM');
    setTimeout(() => child.kill('SIGKILL'), 2000).unref();
  });
}

function exec(command, args, options = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, { ...options, stdio: ['ignore', 'pipe', 'pipe'] });
    let stdout = '';
    let stderr = '';
    child.stdout.on('data', (chunk) => { stdout += chunk; });
    child.stderr.on('data', (chunk) => { stderr += chunk; });
    child.on('error', reject);
    child.on('close', (code) => {
      if (code === 0) {
        resolve({ stdout, stderr });
      } else {
        reject(new Error(`${command} ${args.join(' ')} exited with ${code}: ${stderr}`));
      }
    });
  });
}

function assert(condition, message) {
  if (!condition) {
    throw new Error(message);
  }
}
