// DSHHub plugin builder.
//
// One job: turn an author's source tree into the package that will actually be
// scanned and published. This is the only place in the product that executes
// author-supplied code (install scripts + build scripts), so everything here
// assumes the input is hostile:
//   * nothing outside WORK_DIR and a per-request temp dir is writable
//   * archive entries are validated before extraction, symlinks are refused
//   * every child process gets the remaining time budget and is killed as a
//     process group (a build script that spawns helpers must not outlive it)
//   * only the tail of the output is kept, and absolute paths are redacted
//     before anything is returned or logged
//
// Contract (see builder/README.md and openspec/changes/server-side-plugin-build):
//   POST /build   application/gzip body; meta in X-Dshhub-* headers
//                 200 application/gzip + X-Dshhub-Package-Manager / Build-Duration-Ms
//                 4xx/5xx application/json {code, message, log}
//   GET  /health  200 {"status":"ok"} | 503 {"status":"busy"}

import http from 'node:http';
import { spawn } from 'node:child_process';
import fs from 'node:fs/promises';
import { createWriteStream } from 'node:fs';
import path from 'node:path';
import { pipeline } from 'node:stream/promises';

const WORK_DIR = process.env.DSHHUB_BUILDER_WORK_DIR || '/work';
const BUILD_TIMEOUT_SECONDS = Number(process.env.DSHHUB_BUILDER_BUILD_TIMEOUT_SECONDS || 240);
const MAX_INPUT_BYTES = Number(process.env.DSHHUB_BUILDER_MAX_INPUT_BYTES || 500 * 1024 * 1024);
const MAX_OUTPUT_BYTES = Number(process.env.DSHHUB_BUILDER_MAX_OUTPUT_BYTES || 200 * 1024 * 1024);
const MAX_CONCURRENT = Number(process.env.DSHHUB_BUILDER_MAX_CONCURRENT || 1);
const REGISTRY = process.env.DSHHUB_BUILDER_REGISTRY || '';
const OUTPUT_TAIL_BYTES = 4096;
// `tar -tzf` output is *data*, not a log: it must be read in full or not at all.
// A clipped listing silently breaks two things at once — the unsafe-path check only
// sees the tail, and the wrapper detection reads a half entry name as a top-level
// file, extracts with strip=0 and then cannot find package.json. 5000 source entries
// at ~60 characters each is ~300 KB, so this is a hard ceiling, not a budget.
const MAX_LISTING_BYTES = Number(process.env.DSHHUB_BUILDER_MAX_LISTING_BYTES || 4 * 1024 * 1024);

/** Lockfiles we recognise, and whether we can build that project. */
const PACKAGE_MANAGERS = [
  { name: 'bun', lockfiles: ['bun.lock', 'bun.lockb'], supported: true },
  { name: 'npm', lockfiles: ['package-lock.json'], supported: true },
  { name: 'pnpm', lockfiles: ['pnpm-lock.yaml'], supported: false },
  { name: 'yarn', lockfiles: ['yarn.lock'], supported: false },
];

let running = 0;

class BuildError extends Error {
  constructor(code, httpStatus, message, log = '') {
    super(message);
    this.code = code;
    this.httpStatus = httpStatus;
    this.log = log;
  }
}

const server = http.createServer((req, res) => {
  if (req.method === 'GET' && req.url === '/health') {
    const busy = running >= MAX_CONCURRENT;
    res.writeHead(busy ? 503 : 200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ status: busy ? 'busy' : 'ok', running }));
    return;
  }
  if (req.method === 'POST' && req.url === '/build') {
    handleBuild(req, res).catch((failure) => fail(res, failure));
    return;
  }
  res.writeHead(404, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify({ code: 'not_found', message: 'unknown route' }));
});

async function handleBuild(req, res) {
  if (running >= MAX_CONCURRENT) {
    throw new BuildError('busy', 503, 'builder is already running a build');
  }
  if (req.headers['content-type']?.split(';')[0] !== 'application/gzip') {
    throw new BuildError('bad_request', 400, 'expected an application/gzip body');
  }

  running += 1;
  const started = Date.now();
  const deadline = started + BUILD_TIMEOUT_SECONDS * 1000;
  const requestDir = await fs.mkdtemp(path.join(WORK_DIR, 'build-'));

  try {
    const sourceArchive = path.join(requestDir, 'source.tgz');
    await receive(req, sourceArchive);

    const sourceDir = path.join(requestDir, 'src');
    const outDir = path.join(requestDir, 'out');
    await fs.mkdir(sourceDir, { recursive: true });
    await fs.mkdir(outDir, { recursive: true });
    // Build tools stage through the OS temp dir (bundlers, tsc, esbuild). The rootfs is
    // read-only, so TMPDIR has to point at the per-request dir — otherwise a perfectly
    // ordinary `mkdtemp(os.tmpdir())` fails with EROFS. Per request, not shared: one
    // build must not be able to read another build's leftovers.
    await fs.mkdir(path.join(requestDir, 'tmp'), { recursive: true });
    await extract(sourceArchive, sourceDir);

    const manager = await detectPackageManager(sourceDir);
    const env = buildEnv(requestDir);
    const log = { text: '' };

    await installDependencies(manager, sourceDir, env, deadline, log);
    await runBuildScript(manager, sourceDir, env, deadline, log);
    const tarballPath = await pack(manager, sourceDir, outDir, env, deadline, log);

    const tarball = await fs.readFile(tarballPath);
    if (tarball.length > MAX_OUTPUT_BYTES) {
      throw new BuildError('output_too_large', 413,
        `built package is ${tarball.length} bytes, above the ${MAX_OUTPUT_BYTES} byte limit`,
        redact(log.text, requestDir));
    }

    res.writeHead(200, {
      'Content-Type': 'application/gzip',
      'Content-Length': String(tarball.length),
      'X-Dshhub-Package-Manager': manager.name,
      'X-Dshhub-Build-Duration-Ms': String(Date.now() - started),
      'X-Dshhub-Package-Name': req.headers['x-dshhub-package-name'] || '',
      'X-Dshhub-Package-Version': req.headers['x-dshhub-package-version'] || '',
    });
    res.end(tarball);
  } finally {
    running -= 1;
    await fs.rm(requestDir, { recursive: true, force: true }).catch(() => {});
  }
}

/** Stream the request body to disk, refusing anything above the input limit. */
async function receive(req, target) {
  let received = 0;
  req.on('data', (chunk) => {
    received += chunk.length;
    if (received > MAX_INPUT_BYTES) {
      req.destroy(new BuildError('input_too_large', 413, 'source archive exceeds the input limit'));
    }
  });
  try {
    await pipeline(req, createWriteStream(target, { mode: 0o600 }));
  } catch (failure) {
    if (failure instanceof BuildError) {
      throw failure;
    }
    throw new BuildError('bad_request', 400, 'could not read the request body');
  }
}

/**
 * Extract the archive into `target`.
 *
 * Entry names are validated before extraction (`..`, absolute paths), then the
 * tree is walked to delete symlinks: a symlink pointing outside `target` is the
 * classic escape and `tar` will happily create it.
 */
async function extract(archive, target) {
  const listing = await run('tar', ['-tzf', archive], {
    timeoutMs: 60_000,
    allowFailure: true,
    captureLimit: MAX_LISTING_BYTES,
  });
  if (listing.code !== 0) {
    throw new BuildError('pack_failed', 422, 'source archive is not a readable gzip tarball',
      redact(listing.output, archive));
  }
  // Fail closed: a partial listing would validate and de-duplicate the wrong set of
  // paths. Better to reject loudly than to build something we did not inspect.
  if (listing.truncated) {
    throw new BuildError('too_many_entries', 413,
      `source archive lists more than ${MAX_LISTING_BYTES} bytes of paths; `
      + 'exclude build output and vendored directories from the submission');
  }
  const names = listing.output.split('\n').map((line) => line.trim()).filter(Boolean);
  if (names.length === 0) {
    throw new BuildError('pack_failed', 422, 'source archive is empty');
  }
  for (const name of names) {
    if (name.startsWith('/') || name.split('/').includes('..')) {
      throw new BuildError('unsafe_archive', 422, `source archive contains an unsafe path: ${name}`);
    }
  }

  // npm tarballs are wrapped in `package/`; Git exports may carry one repo dir.
  const tops = new Set(names.map((name) => name.split('/')[0]));
  const strip = [...tops].every((top) => names.some((name) => name.startsWith(`${top}/`))) ? 1 : 0;

  const args = ['-xzf', archive, '-C', target, '--no-same-owner', '--no-same-permissions',
    `--strip-components=${strip}`, '--exclude=__MACOSX'];
  const result = await run('tar', args, { timeoutMs: 120_000, allowFailure: true });
  if (result.code !== 0) {
    throw new BuildError('pack_failed', 422, 'source archive could not be extracted',
      redact(result.output, archive));
  }
  await removeSymlinks(target);
}

async function removeSymlinks(root) {
  const stack = [root];
  while (stack.length > 0) {
    const current = stack.pop();
    const entries = await fs.readdir(current, { withFileTypes: true });
    for (const entry of entries) {
      const full = path.join(current, entry.name);
      if (entry.isSymbolicLink()) {
        await fs.rm(full, { force: true });
      } else if (entry.isDirectory()) {
        stack.push(full);
      }
    }
  }
}

async function detectPackageManager(sourceDir) {
  const names = await fs.readdir(sourceDir);
  for (const manager of PACKAGE_MANAGERS) {
    if (manager.lockfiles.some((lockfile) => names.includes(lockfile))) {
      if (!manager.supported) {
        throw new BuildError('unsupported_package_manager', 400,
          `detected a ${manager.name} project; upload the built package instead`);
      }
      return manager;
    }
  }
  return { name: 'npm', lockfiles: [], supported: true, frozen: false };
}

function buildEnv(requestDir) {
  const env = {
    PATH: process.env.PATH,
    HOME: path.join(requestDir, 'home'),
    // Anything that stages through `os.tmpdir()` lands here; the rootfs is read-only.
    TMPDIR: path.join(requestDir, 'tmp'),
    TMP: path.join(requestDir, 'tmp'),
    TEMP: path.join(requestDir, 'tmp'),
    LANG: 'C.UTF-8',
    CI: '1',
    NO_COLOR: '1',
    npm_config_cache: path.join(requestDir, 'npm-cache'),
    npm_config_fund: 'false',
    npm_config_audit: 'false',
    npm_config_update_notifier: 'false',
    BUN_INSTALL_CACHE_DIR: path.join(requestDir, 'bun-cache'),
  };
  if (REGISTRY) {
    env.npm_config_registry = REGISTRY;
    env.BUN_CONFIG_REGISTRY = REGISTRY;
  }
  return env;
}

async function installDependencies(manager, cwd, env, deadline, log) {
  const lockfile = manager.lockfiles.find(Boolean);
  let command;
  let args;
  if (manager.name === 'bun') {
    command = 'bun';
    args = lockfile ? ['install', '--frozen-lockfile'] : ['install'];
  } else if (lockfile) {
    command = 'npm';
    args = ['ci', '--no-audit', '--no-fund'];
  } else {
    command = 'npm';
    args = ['install', '--no-audit', '--no-fund'];
  }
  const result = await run(command, args, { cwd, env, deadline, allowFailure: true, log });
  if (result.timedOut) {
    throw new BuildError('build_timeout', 504, 'dependency installation exceeded the time budget',
      redact(log.text, cwd));
  }
  if (result.code !== 0) {
    throw new BuildError('install_failed', 422, 'dependency installation failed',
      redact(log.text, cwd));
  }
}

async function runBuildScript(manager, cwd, env, deadline, log) {
  const manifest = JSON.parse(await fs.readFile(path.join(cwd, 'package.json'), 'utf8'));
  const script = manifest.scripts?.build;
  if (!script) {
    // The decision layer only sends us buildable packages, so this is a defensive stop.
    throw new BuildError('build_script_missing', 400, 'package.json declares no build script');
  }
  const result = manager.name === 'bun'
    ? await run('bun', ['run', 'build'], { cwd, env, deadline, allowFailure: true, log })
    : await run('npm', ['run', 'build'], { cwd, env, deadline, allowFailure: true, log });
  if (result.timedOut) {
    throw new BuildError('build_timeout', 504, 'the build script exceeded the time budget',
      redact(log.text, cwd));
  }
  if (result.code !== 0) {
    throw new BuildError('build_failed', 422, `build script exited with code ${result.code}`,
      redact(log.text, cwd));
  }
}

/**
 * Pack with the package manager's own `pack`.
 *
 * Not reimplementing `files` / `.npmignore` is deliberate: those rules decide what
 * the artifact contains, and getting them wrong means the scanned bytes and the
 * published bytes disagree with what the author built.
 */
async function pack(manager, cwd, outDir, env, deadline, log) {
  const result = manager.name === 'bun'
    ? await run('bun', ['pm', 'pack', '--destination', outDir], { cwd, env, deadline, allowFailure: true, log })
    : await run('npm', ['pack', '--pack-destination', outDir], { cwd, env, deadline, allowFailure: true, log });
  if (result.timedOut) {
    throw new BuildError('build_timeout', 504, 'packing exceeded the time budget', redact(log.text, cwd));
  }
  if (result.code !== 0) {
    throw new BuildError('pack_failed', 422, 'packing the built output failed', redact(log.text, cwd));
  }
  const produced = (await fs.readdir(outDir)).filter((name) => name.endsWith('.tgz'));
  if (produced.length !== 1) {
    throw new BuildError('pack_failed', 422,
      `expected exactly one tarball in the output directory, found ${produced.length}`,
      redact(log.text, cwd));
  }
  return path.join(outDir, produced[0]);
}

/**
 * Run one command under the remaining budget.
 *
 * `captureLimit` is how many bytes of output are kept. Build logs only need the tail
 * (that is what an author reads to see why a script failed), but anything read back
 * as data — the archive listing — must raise it, and the caller must check
 * `truncated` before trusting `output`.
 *
 * @returns {{code:number|null, output:string, truncated:boolean, timedOut:boolean}}
 */
function run(command, args, options = {}) {
  const { cwd, env, deadline, allowFailure = false, log,
    captureLimit = OUTPUT_TAIL_BYTES * 2 } = options;
  const budget = deadline ? Math.max(deadline - Date.now(), 1_000) : (options.timeoutMs || 120_000);
  const timeoutMs = deadline ? budget : budget;

  return new Promise((resolve, reject) => {
    const child = spawn(command, args, {
      cwd,
      env: env || process.env,
      detached: true, // own process group: a build script's children die with it
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let output = '';
    let truncated = false;
    let timedOut = false;
    const append = (chunk) => {
      output += chunk.toString('utf8');
      if (output.length > captureLimit) {
        truncated = true;
        output = output.slice(-captureLimit);
      }
    };
    child.stdout.on('data', append);
    child.stderr.on('data', append);

    const timer = setTimeout(() => {
      timedOut = true;
      killTree(child);
    }, timeoutMs);

    child.on('error', (failure) => {
      clearTimeout(timer);
      reject(new BuildError('internal', 500, `could not start ${command}: ${failure.message}`));
    });
    child.on('close', (code) => {
      clearTimeout(timer);
      if (log) {
        log.text = (log.text + '\n' + output).slice(-OUTPUT_TAIL_BYTES * 8);
      }
      const result = { code, output, truncated, timedOut };
      if (!allowFailure && code !== 0 && !timedOut) {
        reject(new BuildError('internal', 500, `${command} exited with code ${code}`, output));
        return;
      }
      resolve(result);
    });
  });
}

function killTree(child) {
  try {
    process.kill(-child.pid, 'SIGKILL');
  } catch {
    child.kill('SIGKILL');
  }
}

/** Strip container paths and escape codes; keep it to the tail so it stays readable. */
function redact(text, ...absolutePaths) {
  let result = (text || '').replace(/\u001B\[[0-9;]*[A-Za-z]/g, '');
  for (const absolute of absolutePaths) {
    if (absolute) {
      result = result.split(absolute).join('<package>');
    }
  }
  result = result.replace(/\/work\/build-[A-Za-z0-9]+/g, '<package>');
  result = result.replace(/\n{3,}/g, '\n\n').trim();
  return result.slice(-4000);
}

function fail(res, failure) {
  if (res.headersSent) {
    res.destroy();
    return;
  }
  const error = failure instanceof BuildError
    ? failure
    : new BuildError('internal', 500, 'builder failed to complete the build');
  if (!(failure instanceof BuildError)) {
    console.error('unexpected builder failure:', failure?.message);
  }
  res.writeHead(error.httpStatus, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify({ code: error.code, message: error.message, log: error.log || '' }));
}

server.listen(Number(process.env.PORT || 8090), '0.0.0.0', () => {
  console.log(`dshhub-builder listening on :${process.env.PORT || 8090} `
    + `(timeout=${BUILD_TIMEOUT_SECONDS}s, maxInput=${MAX_INPUT_BYTES}B, maxOutput=${MAX_OUTPUT_BYTES}B)`);
});

for (const signal of ['SIGTERM', 'SIGINT']) {
  process.on(signal, () => {
    server.close(() => process.exit(0));
  });
}
