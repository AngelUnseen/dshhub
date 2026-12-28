import { spawn } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { closeSync, createReadStream, createWriteStream, openSync } from 'node:fs';
import { access, chmod, lstat, mkdir, mkdtemp, open, readFile, readdir, readlink, realpath, rename, rm, stat, symlink, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { delimiter, dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';
import { Transform, Writable } from 'node:stream';
import { createGzip, createGunzip } from 'node:zlib';
import { pipeline } from 'node:stream/promises';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';
import { createRequire } from 'node:module';

// Host-only CI lanes install CLI fixture dependencies, not the plugin development SDK.
const semver = createRequire(new URL('../../../cli/package.json', import.meta.url))('semver');

// Regression targets are evidence, not the admission policy for future Hosts.
export const testedDshVersions = ['0.2.0-rc.2', '0.2.1-rc.2', '0.2.1-rc.5', '0.2.2-rc.1', '0.2.2-rc.3'];
export const minimumDshVersion = '0.2.0-rc.2';
function isExactVersion(version) {
  return typeof version === 'string' && /^[0-9]/.test(version) && !/\s/.test(version) && semver.valid(version) !== null;
}
export function selectDshVersion(version, family = 'fresh') {
  if (!isExactVersion(version) || semver.lt(version, minimumDshVersion)) {
    throw new Error('Specify an exact DSH release at or above ' + minimumDshVersion + '.');
  }
  if (!['fresh', 'retained'].includes(family)) throw new Error('Unknown Cordis family.');
  if (!semver.eq(version, minimumDshVersion) && family === 'retained') throw new Error(`DSH ${version} requires the current Cordis family.`);
  return version;
}
/** Match the release-series Node floor without rejecting newer Node majors. */
export function assertHostNodeVersion(dshVersion, nodeVersion = process.versions.node) {
  selectDshVersion(dshVersion);
  const minimum = semver.gte(dshVersion, '0.2.2-0') ? '24.9.0' : '24.2.0';
  if (!isExactVersion(nodeVersion)
    || semver.prerelease(nodeVersion) !== null || semver.lt(nodeVersion, minimum)) {
    throw new Error(`DSH ${dshVersion} smoke requires Node >=${minimum}.`);
  }
}

export function scenarioProbes(scenario = 'smoke') {
  if (scenario === 'smoke') return ['runtime-baseline', 'plugin-lifecycle', 'skill-availability'];
  if (scenario === 'skill-toggle' || scenario === 'skill-toggle-watch-off') return ['runtime-baseline', scenario];
  throw new Error('Unsupported Host scenario');
}

const PNPM_VERSION = '10.33.0';
// Bump only when the dependency install inputs or archive format change.
export const DEPENDENCY_ARCHIVE_VERSION = '1';
const NPM_REGISTRY = 'https://registry.npmjs.org';
const TAR_BLOCK = 512;
const MAX_ARCHIVE_BYTES = 512 * 1024 * 1024;
const MAX_UNPACKED_BYTES = 3 * 1024 * 1024 * 1024;
const MAX_ENTRY_BYTES = 512 * 1024 * 1024;
const MAX_ENTRIES = 200000;
const CACHE_ENTRY_NAME = /^dsh-deps-v[0-9]+-[A-Za-z0-9._-]+\.(tgz|json)$/;
const CACHE_TEMP_NAME = /^dsh-deps-v[0-9]+-[A-Za-z0-9._-]+\.(tgz|json)\.tmp-[A-Za-z0-9-]+$/;

export const retainedCordisFamily = {
  '@deepseek-ai/cordis': '4.0.4',
  '@deepseek-ai/cordis-plugin-loader': '1.0.5',
  '@deepseek-ai/cordis-plugin-include': '1.0.9',
  '@deepseek-ai/cordis-plugin-timer': '1.1.6',
};

export function hostInstallManifest(family) {
  if (!['fresh', 'retained'].includes(family)) throw new Error('Unknown Cordis family.');
  return { private: true, type: 'module', ...(family === 'retained' ? { overrides: retainedCordisFamily } : {}) };
}

export function profileInstallManifest(manifest, family) {
  hostInstallManifest(family); // Reject unknown modes before writing any fixture configuration.
  return family === 'retained' ? { ...manifest, pnpm: { ...manifest.pnpm,
    overrides: { ...manifest.pnpm?.overrides, ...retainedCordisFamily } } } : manifest;
}

/** Complete dependency layer identity: changing application version/UI/config does not change it. */
export function dependencySpec(options = {}) {
  const cordisFamily = options.cordisFamily ?? 'fresh';
  const dshVersion = selectDshVersion(options.dshVersion ?? '0.2.0-rc.2', cordisFamily);
  return {
    archiveVersion: DEPENDENCY_ARCHIVE_VERSION,
    dshVersion,
    cordisFamily,
    platform: options.platform ?? process.platform,
    arch: options.arch ?? process.arch,
    nodeVersion: options.nodeVersion ?? process.versions.node,
    npmVersion: options.npmVersion ?? process.versions.npm ?? '',
    pnpmVersion: options.pnpmVersion ?? PNPM_VERSION,
    manifest: hostInstallManifest(cordisFamily),
    npmArgs: ['install', '--prefer-dedupe', '--timing', '--loglevel=http', '--ignore-scripts',
      '--no-audit', '--no-fund', '--registry=' + NPM_REGISTRY],
  };
}

export function dependencyCacheKey(spec) {
  const slug = value => String(value).replace(/[^A-Za-z0-9._-]+/g, '-');
  const digest = createHash('sha256').update(JSON.stringify(spec)).digest('hex').slice(0, 16);
  return `dsh-deps-v${DEPENDENCY_ARCHIVE_VERSION}-${slug(spec.platform)}-${slug(spec.arch)}-node-${slug(spec.nodeVersion)}-${spec.cordisFamily}-${digest}`;
}

export function dependencyArchivePaths(cacheDirectory, key) {
  return { manifest: join(cacheDirectory, `${key}.json`), archive: join(cacheDirectory, `${key}.tgz`) };
}

// No shell or .cmd invocation: npm and the probe run with this exact Node binary.
// On Windows taskkill attempts tree termination while the parent still exists;
// the independent cleanup deadline also covers a failed/hung taskkill process.
function terminateTree(child) {
  if (!child.pid) return;
  if (process.platform === 'win32') {
    const fallback = () => { try { child.kill('SIGKILL'); } catch { /* The cleanup deadline still rejects. */ } };
    const killer = spawn(join(process.env.SystemRoot ?? 'C:\\Windows', 'System32/taskkill.exe'),
      ['/PID', String(child.pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true, timeout: 5000 });
    killer.once('error', fallback);
    killer.once('exit', code => { if (code !== 0) fallback(); });
  } else {
    try { process.kill(-child.pid, 'SIGKILL'); }
    catch (error) { if (error.code !== 'ESRCH') child.kill('SIGKILL'); }
  }
}

export async function runBounded(args, { cwd, env, log, timeoutMs, signal,
  terminateProcess = terminateTree, cleanupTimeoutMs = 10000 }) {
  signal?.throwIfAborted();
  let executable = process.execPath;
  let launchArgs = args;
  if (process.platform === 'win32') {
    const configuration = join(dirname(log), `job-${randomUUID()}.json`);
    await writeFile(configuration, JSON.stringify({ executable, arguments: args, cwd }), { flag: 'wx', mode: 0o600 });
    executable = join(process.env.SystemRoot ?? 'C:\\Windows', 'System32/WindowsPowerShell/v1.0/powershell.exe');
    launchArgs = ['-NoProfile', '-NonInteractive', '-File', fileURLToPath(new URL('./windows-job.ps1', import.meta.url)),
      '-Configuration', configuration];
  }
  const fd = openSync(log, 'wx', 0o600);
  let child;
  try {
    child = spawn(executable, launchArgs, { cwd, env, stdio: ['ignore', fd, fd],
      detached: process.platform !== 'win32', windowsHide: true });
  } finally { closeSync(fd); }
  let stopped = false;
  let cleanupTimer;
  let rejectCleanup;
  const terminate = () => {
    if (stopped) return;
    stopped = true;
    cleanupTimer = setTimeout(() => {
      try { child.kill('SIGKILL'); } catch { /* Report failure without waiting indefinitely for exit. */ }
      rejectCleanup(Object.assign(new Error('Process cleanup deadline reached.'), { code: 'CLEANUP_DEADLINE' }));
    }, cleanupTimeoutMs);
    try { terminateProcess(child); }
    catch { try { child.kill('SIGKILL'); } catch { /* The cleanup deadline still rejects. */ } }
  };
  const timer = setTimeout(terminate, timeoutMs);
  signal?.addEventListener('abort', terminate, { once: true });
  try {
    await new Promise((resolveExit, reject) => {
      rejectCleanup = reject;
      child.once('error', () => reject(Object.assign(new Error('Process failed to start; inspect private logs.'), { code: 'SPAWN_FAILED' })));
      child.once('exit', code => code === 0 && !stopped ? resolveExit() : reject(Object.assign(new Error(
        stopped ? 'Process deadline or cancellation reached.' : 'Process failed; inspect private logs.'),
      { code: stopped ? 'DEADLINE_OR_CANCELLED' : 'PROCESS_FAILED' })));
      if (signal?.aborted) terminate();
    });
  } finally {
    clearTimeout(timer);
    clearTimeout(cleanupTimer);
    signal?.removeEventListener('abort', terminate);
    // POSIX groups remain addressable after their leader exits. The Windows
    // wrapper closes its Job only after all command descendants have terminated.
    if (process.platform !== 'win32') terminateTree(child);
  }
}

export async function selectTarball(input) {
  let target = await realpath(resolve(input));
  if ((await stat(target)).isDirectory()) {
    const candidates = (await readdir(target)).filter(name => name.endsWith('.tgz'));
    if (candidates.length !== 1) throw new Error('Artifact directory must contain exactly one .tgz.');
    target = await realpath(join(target, candidates[0]));
  }
  if (!target.endsWith('.tgz') || !(await stat(target)).isFile()) throw new Error('Candidate must be a .tgz file.');
  return target;
}

export function safeAvailabilityCheckpoint(value) {
  if (!value || typeof value !== 'object') return undefined;
  const scenarios = ['setup', 'user-install', 'user-winner', 'project-install', 'project-winner', 'user-shadowed', 'remote', 'by-name', 'content-modified', 'skill-missing', 'directory-missing', 'policy', 'absent', 'incomplete-provider', 'failed-provider'];
  const checkpoints = ['setup', 'install', 'install-poll', 'reference', 'before-digest', 'execute', 'assertion', 'after-digest', 'mutation', 'mutation-apply', 'mutation-restore'];
  const assertions = ['none', 'isError', 'kind', 'schemaVersion', 'association', 'scope', 'integrity', 'discovery', 'name', 'reason', 'invocation', 'installation', 'namespace', 'slug', 'version', 'fingerprint', 'render', 'privacy', 'unchanged', 'accepted', 'completed', 'reference'];
  if (!scenarios.includes(value.scenario) || !checkpoints.includes(value.checkpoint) || !assertions.includes(value.assertion)) return undefined;
  const result = { scenario: value.scenario, checkpoint: value.checkpoint, assertion: value.assertion };
  const osCodes = ['EACCES', 'EPERM', 'EBUSY', 'ENOENT', 'ENOTEMPTY', 'EEXIST', 'EXDEV', 'EIO', 'ETIMEDOUT'];
  for (const field of ['osCode', 'restoreOsCode']) if (osCodes.includes(value[field])) result[field] = value[field];
  const statuses = ['accepted', 'not-confirmed', 'awaiting-confirmation', 'cancelled'];
  // Mirror the public installationFailureCodes contract; never forward error messages or IDs.
  const codes = ['CONTEXT_STALE', 'REQUEST_CONFLICT', 'SOURCE_NOT_CONFIGURED', 'SOURCE_DENIED',
    'SKILL_UNAVAILABLE', 'RATE_LIMITED', 'SOURCE_UNAVAILABLE', 'TARGET_UNAVAILABLE', 'UNCONFIRMED'];
  if (statuses.includes(value.install?.status)) {
    result.install = { status: value.install.status };
    if (codes.includes(value.install.code)) result.install.code = value.install.code;
    const reasons = ['AGENT', 'CWD', 'SOURCE', 'FS', 'POLICY', 'RUNTIME', 'DETAIL', 'TARGET', 'HOST_MISMATCH'];
    if (value.install.code === 'CONTEXT_STALE' && reasons.includes(value.install.reason)) result.install.reason = value.install.reason;
  }
  return result;
}

export function safeToggleCheckpoint(value) {
  if (!value || typeof value !== 'object') return undefined;
  const scenarios = ['setup', 'install', 'initial-discovery', 'watch-off-disable', 'watch-off-diagnosis', 'watch-off-uninstall', 'cancel', 'disable', 'disabled-files', 'disabled-use', 'enable', 'disable-again', 'disabled-upgrade', 'disabled-uninstall', 'same-name-install', 'same-name-disable', 'same-name-fallback', 'same-name-diagnosis', 'cleanup'];
  const assertions = ['none', 'invoke', 'operation', 'discovery', 'equal', 'notEqual', 'deepEqual', 'rejects', 'truthy'];
  if (!scenarios.includes(value.scenario) || !assertions.includes(value.assertion)) return undefined;
  return { scenario: value.scenario, assertion: value.assertion };
}

export function safeFixtureLocation(value) {
  if (value?.fixture !== 'skill-toggle-fixture.mjs' || !Number.isInteger(value.line) || value.line < 1 || value.line > 10000) return undefined;
  return { fixture: value.fixture, line: value.line };
}

export function safeOperationObservation(value) {
  if (!value || typeof value !== 'object') return undefined;
  const fields = {
    phase: ['accepted', 'staging', 'revalidating', 'committing', 'recovering', 'completed', 'failed', 'recovery-required', 'unknown'],
    files: ['pending', 'installed', 'already-installed', 'upgraded', 'removed', 'stale-record-removed', 'enabled', 'disabled', 'failed', 'unknown'],
    discovery: ['unconfirmed', 'confirmed', 'failed'], recovery: ['not-needed', 'restored', 'incomplete', 'unknown'],
  };
  const safe = {};
  for (const [name, allowed] of Object.entries(fields)) if (allowed.includes(value[name])) safe[name] = value[name];
  if (typeof value.deadlineReached === 'boolean') safe.deadlineReached = value.deadlineReached;
  return Object.keys(safe).length ? safe : undefined;
}

const diagnosticCodes = ['EACCES', 'EPERM', 'ENOENT', 'EEXIST', 'ENOSPC', 'EBUSY', 'EXDEV', 'ENOTEMPTY', 'EIO', 'ELOCKED', 'ECONNRESET', 'ECONNREFUSED', 'ETIMEDOUT', 'ENOTFOUND', 'EAI_AGAIN', 'AUTHORIZATION', 'NETWORK', 'FILESYSTEM', 'INVALID_INPUT', 'VALIDATION', 'UNCLASSIFIED'];
export function safeHostFailureCodes(value) {
  return Array.isArray(value) ? diagnosticCodes.filter(code => value.includes(code)) : [];
}
export function knownHostFailureCodes(log) {
  // Observed codes are diagnostic hints, not attribution of the assertion's cause.
  return diagnosticCodes.filter(code => new RegExp('\\b' + code + '\\b').test(log));
}

export function safeProbeFailure(log, probe) {
  const stages = ['setup', 'validate-root', 'prepare-fixture', 'fixture-ports', 'registry-ready', 'host-result', 'host-assertion'];
  const codes = ['PROBE_FAILED', 'REGISTRY_EXITED', 'REGISTRY_TIMEOUT', 'CHILD_EXITED', 'HOST_ASSERTION_FAILED', 'HOST_RESULT_TIMEOUT'];
  for (const line of log.trim().split('\n').reverse()) {
    let result;
    try { result = JSON.parse(line); } catch { continue; }
    if (result?.passed === false && result.probe === probe && stages.includes(result.stage)
      && codes.includes(result.failureCode)) {
      const safe = { stage: result.stage, code: result.failureCode };
      if (result.diagnostics) {
        const observer = result.diagnostics.observer?.stage;
        const states = ['imported', 'applied', 'validation-failed', 'validated', 'running', 'completed', 'assertion-failed'];
        safe.observer = states.includes(observer) ? observer : 'not-observed';
        const validation = result.diagnostics.observer?.validation;
        if (['root-realpath', 'temporary-realpath', 'temporary-containment', 'home-identity'].includes(validation)) {
          safe.validation = validation;
        }
        const availability = safeAvailabilityCheckpoint(result.diagnostics.availability);
        if (probe === 'skill-availability' && availability) safe.availability = availability;
        if (['skill-toggle', 'skill-toggle-watch-off'].includes(probe)) {
          const toggle = safeToggleCheckpoint(result.diagnostics.toggle);
          const location = safeFixtureLocation(result.diagnostics.location);
          if (toggle) safe.toggle = toggle;
          if (location) safe.location = location;
        }
        if (['skill-availability', 'skill-toggle', 'skill-toggle-watch-off'].includes(probe)) {
          const operation = safeOperationObservation(result.diagnostics.operation);
          if (operation) safe.operation = operation;
          const codes = safeHostFailureCodes(result.diagnostics.observedHostCodes);
          if (codes.length) safe.observedHostCodes = codes;
        }
        safe.dependencies = {};
        for (const name of ['loader', 'pluginPackages', 'clientModules', 'skillhub']) {
          const present = result.diagnostics.dependencies?.[name];
          if (typeof present === 'boolean') safe.dependencies[name] = present;
        }
      }
      return safe;
    }
  }
  return undefined;
}

// npm emits completed timers incrementally with --timing, even when killed before
// its final timing.json. Never expose arbitrary timer names, URLs or log lines.
const npmPreparationLogLimit = 1024 * 1024;
export function summarizeNpmPreparation(log, truncated = false) {
  const phases = new Set(['idealTree', 'idealTree:init', 'idealTree:userRequests', 'idealTree:buildDeps',
    'idealTree:fixDepFlags', 'reify', 'reify:loadTrees', 'reify:diffTrees', 'reify:retireShallow',
    'reify:createSparse', 'reify:loadBundles', 'reify:unpack', 'reify:unretire', 'reify:build',
    'reify:trash', 'reify:save', 'command:install']);
  const result = { completedTimingsMs: {}, lastCompletedPhase: null,
    cacheObservations: { hit: 0, miss: 0, revalidated: 0 }, truncated: truncated || log.length > npmPreparationLogLimit };
  let bounded = log.slice(-npmPreparationLogLimit);
  if (result.truncated) {
    const newline = bounded.indexOf('\n');
    bounded = newline < 0 ? '' : bounded.slice(newline + 1);
  }
  for (const line of bounded.split('\n')) {
    const timer = /^npm timing ([A-Za-z:]+) Completed in ([0-9]+)ms\r?$/.exec(line);
    if (timer && phases.has(timer[1])) {
      const elapsed = Number(timer[2]);
      if (Number.isSafeInteger(elapsed) && elapsed <= 3600000) {
        result.completedTimingsMs[timer[1]] = elapsed;
        result.lastCompletedPhase = timer[1];
      }
    }
    const request = /^npm http fetch GET [0-9]{3} \S+ [0-9]+ms \(cache (hit|miss|revalidated)\)\r?$/.exec(line);
    if (request) result.cacheObservations[request[1]]++;
    // npm also logs package-cache lookups separately from HTTP fetch responses.
    if (/^npm http cache \S+ [0-9]+ms \(cache hit\)\r?$/.test(line)) result.cacheObservations.hit++;
  }
  return result;
}

async function readPreparationLog(path) {
  let file;
  try {
    file = await open(path, 'r');
    const { size } = await file.stat();
    const buffer = Buffer.alloc(Math.min(size, npmPreparationLogLimit));
    const { bytesRead } = await file.read(buffer, 0, buffer.length, Math.max(0, size - buffer.length));
    return { text: buffer.subarray(0, bytesRead).toString('utf8'), truncated: size > buffer.length };
  } catch { return { text: '', truncated: false }; }
  finally { await file?.close(); }
}

/** Only the trusted temporary anchor is canonicalized; never resolve unverified descendants. */
async function validateTemporaryDirectory(path) {
  if (!isAbsolute(path)) throw new Error('Dependency directory must be an absolute temporary directory.');
  const bases = [tmpdir()];
  if (process.env.CI && process.env.RUNNER_TEMP && isAbsolute(process.env.RUNNER_TEMP)) bases.push(process.env.RUNNER_TEMP);
  const target = resolve(path);
  for (const base of bases) {
    const basePath = resolve(base);
    const canonicalBase = await realpath(basePath);
    const suffix = [basePath, canonicalBase].map(anchor => relative(anchor, target))
      .find(value => value && value !== '..' && !value.startsWith('..' + sep) && !isAbsolute(value));
    if (!suffix) continue;
    let current = canonicalBase;
    const parts = suffix.split(sep);
    for (const [index, part] of parts.entries()) {
      current = join(current, part);
      await mkdir(current, { mode: 0o700 }).catch(error => { if (error.code !== 'EEXIST') throw error; });
      const info = await lstat(current);
      if (!info.isDirectory() || info.isSymbolicLink() || (process.getuid && info.uid !== process.getuid())
        || (process.platform !== 'win32' && index < parts.length - 1 && (info.mode & 0o022) !== 0)) {
        throw new Error('Dependency directory must contain only current-user directories without links.');
      }
    }
    await chmod(current, 0o700);
    return current;
  }
  throw new Error('Dependency directory must be below the current temporary directory.');
}

/** CI cache holds only a single archive plus its small manifest, never ~100k loose files. */
export async function prepareDependencyCache(path) {
  const directory = await validateTemporaryDirectory(path);
  const entries = await readdir(directory, { withFileTypes: true });
  for (const entry of entries) {
    if (entry.isSymbolicLink() || !entry.isFile()
      || (!CACHE_ENTRY_NAME.test(entry.name) && !CACHE_TEMP_NAME.test(entry.name))) {
      throw new Error('Invalid dependency cache entry.');
    }
  }
  return { path: directory, populated: entries.some(entry => CACHE_ENTRY_NAME.test(entry.name)) };
}

/** Ephemeral runner-local unpacked dependency reuse; never uploaded to CI cache. */
export async function prepareDependencyStore(path) {
  return { path: await validateTemporaryDirectory(path) };
}

export async function sha256File(path) {
  const hash = createHash('sha256');
  await pipeline(createReadStream(path), new Writable({
    write(chunk, _encoding, done) { hash.update(chunk); done(); },
  }));
  return hash.digest('hex');
}

export async function writeDependencyManifest(path, manifest) {
  const temporary = `${path}.tmp-${randomUUID()}`;
  try {
    await writeFile(temporary, JSON.stringify(manifest, null, 2) + '\n', { mode: 0o600 });
    await rename(temporary, path);
  } catch (error) {
    await rm(temporary, { force: true }).catch(() => {});
    throw error;
  }
}

export async function readDependencyManifest(manifestPath, key, spec) {
  let parsed;
  try { parsed = JSON.parse(await readFile(manifestPath, 'utf8')); }
  catch { return null; }
  if (parsed?.key !== key || JSON.stringify(parsed.spec) !== JSON.stringify(spec)
    || !Number.isSafeInteger(parsed.entryCount) || parsed.entryCount < 1 || parsed.entryCount > MAX_ENTRIES
    || !Number.isSafeInteger(parsed.size) || parsed.size < 1 || parsed.size > MAX_ARCHIVE_BYTES
    || typeof parsed.sha256 !== 'string' || !/^[0-9a-f]{64}$/.test(parsed.sha256)) return null;
  return parsed;
}

function octal(value, length) {
  if (!Number.isSafeInteger(value) || value < 0) throw new Error('Invalid tar field.');
  return Buffer.from(value.toString(8).padStart(length - 1, '0') + '\0', 'ascii');
}

export function tarHeader({ name, size = 0, mode = 0o644, typeflag = '0', linkname = '' }) {
  const header = Buffer.alloc(TAR_BLOCK);
  header.write(name.slice(0, 100), 0, 100, 'utf8');
  octal(mode & 0o7777, 8).copy(header, 100);
  octal(0, 8).copy(header, 108); // uid
  octal(0, 8).copy(header, 116); // gid
  octal(size, 12).copy(header, 124);
  octal(0, 12).copy(header, 136); // fixed mtime for reproducible archives
  header.fill(0x20, 148, 156);
  header.write(typeflag, 156, 1, 'ascii');
  header.write(linkname.slice(0, 100), 157, 100, 'utf8');
  header.write('ustar\0', 257, 6, 'ascii');
  header.write('00', 263, 2, 'ascii');
  const checksum = header.reduce((sum, byte) => sum + byte, 0);
  header.write(checksum.toString(8).padStart(6, '0') + '\0 ', 148, 8, 'ascii');
  return header;
}

export function paxRecord(key, value) {
  const body = ` ${key}=${value}\n`;
  const bodyBytes = Buffer.byteLength(body, 'utf8');
  let length = bodyBytes;
  while (String(length).length + bodyBytes !== length) length = String(length).length + bodyBytes;
  return `${length}${body}`;
}

function parsePax(buffer) {
  const result = {};
  let offset = 0;
  while (offset < buffer.length) {
    const space = buffer.indexOf(0x20, offset);
    if (space < 0) throw new Error('Invalid dependency archive PAX record.');
    const length = Number(buffer.subarray(offset, space).toString('ascii'));
    if (!Number.isSafeInteger(length) || length < space - offset + 2 || offset + length > buffer.length) {
      throw new Error('Invalid dependency archive PAX record.');
    }
    if (buffer[offset + length - 1] !== 0x0a) throw new Error('Invalid dependency archive PAX record.');
    const record = buffer.subarray(space + 1, offset + length - 1);
    const equals = record.indexOf(0x3d);
    if (equals > 0) result[record.subarray(0, equals).toString('utf8')] = record.subarray(equals + 1).toString('utf8');
    offset += length;
  }
  return result;
}

function readCString(block, start, length) {
  let end = start;
  while (end < start + length && block[end] !== 0) end++;
  return block.subarray(start, end).toString('utf8');
}

function parseOctal(block, start, length) {
  const text = readCString(block, start, length).trim();
  if (!/^[0-7]+$/.test(text)) throw new Error('Invalid dependency archive header field.');
  const value = parseInt(text, 8);
  if (!Number.isSafeInteger(value)) throw new Error('Invalid dependency archive header field.');
  return value;
}

export function parseTarHeader(block) {
  if (block.length !== TAR_BLOCK) throw new Error('Truncated dependency archive header.');
  const checksum = parseOctal(block, 148, 8);
  const unsigned = block.reduce((sum, byte, index) => sum + (index >= 148 && index < 156 ? 0x20 : byte), 0);
  if (checksum !== unsigned) throw new Error('Invalid dependency archive checksum.');
  const name = readCString(block, 0, 100);
  const prefix = readCString(block, 345, 155);
  return { name: prefix ? `${prefix}/${name}` : name,
    mode: parseOctal(block, 100, 8), size: parseOctal(block, 124, 12),
    typeflag: String.fromCharCode(block[156]), linkname: readCString(block, 157, 100) };
}

function safeArchivePath(value) {
  const normalized = String(value ?? '').replace(/\\/g, '/');
  if (!normalized || normalized.startsWith('/') || /^[A-Za-z]:/.test(normalized)
    || normalized.split('/').some(part => !part || part === '.' || part === '..')) {
    throw new Error('Unsafe dependency archive path.');
  }
  return normalized;
}

function isWithin(root, candidate) {
  const normalize = value => process.platform === 'win32' ? value.toLowerCase() : value;
  const base = normalize(root);
  const child = normalize(candidate);
  return child === base || child.startsWith(base + sep);
}

function safeArchiveLink(root, destination, target) {
  if (!target || isAbsolute(target)) throw new Error('Unsafe dependency archive link.');
  const resolved = resolve(dirname(destination), target);
  if (!isWithin(root, resolved)) throw new Error('Unsafe dependency archive link.');
  return resolved;
}

async function* headerBlocks({ name, size = 0, mode = 0o644, typeflag = '0', linkname = '' }) {
  const nameBytes = Buffer.from(name, 'utf8');
  const linkBytes = Buffer.from(linkname, 'utf8');
  if (nameBytes.length > 100 || linkBytes.length > 100) {
    let records = paxRecord('path', name);
    if (linkBytes.length > 100) records += paxRecord('linkpath', linkname);
    const paxData = Buffer.from(records, 'utf8');
    yield tarHeader({ name: `PaxHeader/${randomUUID().slice(0, 8)}`, size: paxData.length, mode: 0o644, typeflag: 'x' });
    yield paxData;
    const pad = (TAR_BLOCK - (paxData.length % TAR_BLOCK)) % TAR_BLOCK;
    if (pad) yield Buffer.alloc(pad);
  }
  yield tarHeader({ name: nameBytes.length > 100 ? `PaxHeader/${randomUUID().slice(0, 8)}` : name,
    size, mode, typeflag, linkname: linkBytes.length > 100 ? '' : linkname });
}

async function* dependencyTarEntries(nodeModulesDir, counter) {
  const root = await realpath(resolve(nodeModulesDir));
  const stack = [{ dir: root, prefix: '' }];
  while (stack.length) {
    const { dir, prefix } = stack.pop();
    const entries = (await readdir(dir, { withFileTypes: true }))
      .sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0));
    for (const entry of entries) {
      if (++counter.count > MAX_ENTRIES) throw new Error('Dependency tree exceeds archive entry limit.');
      const name = prefix ? `${prefix}/${entry.name}` : entry.name;
      const full = join(dir, entry.name);
      if (entry.isDirectory()) {
        yield* headerBlocks({ name, typeflag: '5', mode: 0o755 });
        stack.push({ dir: full, prefix: name });
      } else if (entry.isFile()) {
        const info = await lstat(full);
        if (info.size > MAX_ENTRY_BYTES) throw new Error('Dependency file exceeds archive size limit.');
        yield* headerBlocks({ name, size: info.size, mode: info.mode & 0o111 ? 0o755 : 0o644 });
        const file = await open(full, 'r');
        try {
          const buffer = Buffer.allocUnsafe(Math.min(64 * 1024, Math.max(1, info.size)));
          let remaining = info.size;
          while (remaining > 0) {
            const { bytesRead } = await file.read(buffer, 0, Math.min(buffer.length, remaining));
            if (!bytesRead) throw new Error('Short read while archiving dependency tree.');
            yield buffer.subarray(0, bytesRead);
            remaining -= bytesRead;
          }
        } finally { await file.close(); }
        const pad = (TAR_BLOCK - (info.size % TAR_BLOCK)) % TAR_BLOCK;
        if (pad) yield Buffer.alloc(pad);
      } else if (entry.isSymbolicLink()) {
        let target = await readlink(full);
        if (isAbsolute(target)) {
          if (!isWithin(root, target)) throw new Error('Unsafe symlink in dependency tree.');
          target = relative(dirname(full), resolve(target));
        }
        safeArchiveLink(root, full, target);
        yield* headerBlocks({ name, typeflag: '2', linkname: target, mode: 0o777 });
      } else {
        throw new Error('Unsupported entry type in dependency tree.');
      }
    }
  }
  yield Buffer.alloc(TAR_BLOCK * 2);
}

/** Archive the completed DSH dependency tree into one file (~100k small files -> 1 upload). */
export async function packDependencyTree(nodeModulesDir, archivePath) {
  const temporary = `${archivePath}.tmp-${randomUUID()}`;
  const hash = createHash('sha256');
  const counter = { count: 0 };
  let size = 0;
  const meter = new Transform({
    transform(chunk, _encoding, done) { hash.update(chunk); size += chunk.length; done(null, chunk); },
  });
  try {
    await pipeline(dependencyTarEntries(nodeModulesDir, counter), createGzip({ level: 6 }), meter,
      createWriteStream(temporary, { mode: 0o600 }));
    if (size > MAX_ARCHIVE_BYTES) throw new Error('Dependency archive exceeds size limit.');
    await rename(temporary, archivePath);
    return { size, sha256: hash.digest('hex'), entryCount: counter.count };
  } catch (error) {
    await rm(temporary, { force: true }).catch(() => {});
    throw error;
  }
}

async function* tarBlocks(stream) {
  let carry = Buffer.alloc(0);
  for await (const chunk of stream) {
    const part = Buffer.concat([carry, chunk]);
    const usable = Math.floor(part.length / TAR_BLOCK) * TAR_BLOCK;
    for (let offset = 0; offset < usable; offset += TAR_BLOCK) yield part.subarray(offset, offset + TAR_BLOCK);
    carry = part.subarray(usable);
  }
  if (carry.length) throw new Error('Truncated dependency archive.');
}

async function writeAll(handle, buffer) {
  let offset = 0;
  while (offset < buffer.length) {
    const { bytesWritten } = await handle.write(buffer, offset, buffer.length - offset);
    if (!bytesWritten) throw new Error('Short write while extracting dependency archive.');
    offset += bytesWritten;
  }
}

/** Restore the archived dependency tree without npm reify or loose-file CI cache I/O. */
export async function extractDependencyArchive(archivePath, manifest, targetNodeModules) {
  await mkdir(targetNodeModules, { recursive: true, mode: 0o755 });
  const root = await realpath(resolve(targetNodeModules));
  let entryCount = 0;
  let totalBytes = 0;
  let pending = null;
  let pax = {};
  let failure = null;
  const finishPending = async () => {
    if (pending?.type === 'file') await pending.handle.close();
    pending = null;
  };
  try {
    await pipeline(createReadStream(archivePath), createGunzip(), async source => {
      try {
        for await (const block of tarBlocks(source)) {
          if (pending) {
            const chunk = pending.remaining >= TAR_BLOCK ? block : block.subarray(0, pending.remaining);
            if (pending.type === 'pax') pending.buffer.push(chunk);
            else {
              totalBytes += chunk.length;
              if (totalBytes > MAX_UNPACKED_BYTES) throw new Error('Dependency archive exceeds unpacked size limit.');
              await writeAll(pending.handle, chunk);
            }
            pending.remaining -= chunk.length;
            if (pending.remaining === 0) {
              if (pending.type === 'pax') pax = parsePax(Buffer.concat(pending.buffer));
              await finishPending();
            }
            continue;
          }
          if (block.every(byte => byte === 0)) break; // End-of-archive marker.
          const header = parseTarHeader(block);
          if (header.size > MAX_ENTRY_BYTES) throw new Error('Dependency archive entry exceeds size limit.');
          if (header.typeflag === 'x') {
            pending = { type: 'pax', remaining: header.size, buffer: [] };
            if (pending.remaining === 0) pax = {};
            continue;
          }
          const name = safeArchivePath(pax.path ?? header.name);
          const linkname = pax.linkpath ?? header.linkname;
          const destination = join(root, ...name.split('/'));
          if (!isWithin(root, destination)) throw new Error('Unsafe dependency archive path.');
          if (++entryCount > MAX_ENTRIES || entryCount > manifest.entryCount) throw new Error('Dependency archive entry count mismatch.');
          pax = {};
          if (header.typeflag === '5') {
            if (header.size !== 0) throw new Error('Invalid dependency archive directory entry.');
            await mkdir(destination, { recursive: true, mode: 0o755 });
          } else if (header.typeflag === '0') {
            await mkdir(dirname(destination), { recursive: true, mode: 0o755 });
            const file = await open(destination, 'w', header.mode & 0o777 || 0o644);
            pending = { type: 'file', remaining: header.size, handle: file };
          } else if (header.typeflag === '2') {
            if (header.size !== 0) throw new Error('Invalid dependency archive link entry.');
            const resolvedTarget = safeArchiveLink(root, destination, linkname);
            await mkdir(dirname(destination), { recursive: true, mode: 0o755 });
            await symlink(process.platform === 'win32' ? resolvedTarget : linkname, destination,
              process.platform === 'win32' ? 'junction' : 'file');
          } else {
            throw new Error('Unsupported dependency archive entry type.');
          }
          if (pending?.remaining === 0) await finishPending();
        }
      } catch (error) {
        failure = error;
        throw error;
      }
    });
    if (failure) throw failure;
    await finishPending();
    if (entryCount !== manifest.entryCount) throw new Error('Dependency archive entry count mismatch.');
    await access(join(root, '@deepseek-ai/dsh/lib/bin.js'));
    await access(join(root, 'pnpm/package.json'));
    return { entryCount, unpackedBytes: totalBytes, archiveBytes: (await stat(archivePath)).size };
  } catch (error) {
    await finishPending().catch(() => {});
    await rm(targetNodeModules, { recursive: true, force: true }).catch(() => {});
    throw failure ?? error;
  }
}

export async function linkDependencyTree(sourceNodeModules, root) {
  await mkdir(root, { recursive: true, mode: 0o700 });
  const target = join(root, 'node_modules');
  await symlink(await realpath(sourceNodeModules), target, process.platform === 'win32' ? 'junction' : 'dir');
  if (await realpath(target) !== await realpath(sourceNodeModules)) {
    throw new Error('Dependency link escaped the application shell.');
  }
}

export async function readStoreManifest(storeRoot, key, spec) {
  let parsed;
  try { parsed = JSON.parse(await readFile(join(storeRoot, 'manifest.json'), 'utf8')); }
  catch { return null; }
  if (parsed?.key !== key || JSON.stringify(parsed.spec) !== JSON.stringify(spec)) return null;
  try {
    await access(join(storeRoot, 'node_modules/@deepseek-ai/dsh/lib/bin.js'));
    await access(join(storeRoot, 'node_modules/pnpm/package.json'));
    return parsed;
  } catch { return null; }
}

export function isolatedEnvironment(root, inherited = process.env) {
  // In particular, do not inherit model credentials, DSH overrides or Node preload hooks.
  const allowed = /^(PATH|SystemRoot|WINDIR|COMSPEC|PATHEXT|TEMP|TMP|TMPDIR|LANG|LC_ALL|HTTPS?_PROXY|ALL_PROXY|NO_PROXY|CI)$/i;
  const env = Object.fromEntries(Object.entries(inherited).filter(([key]) => allowed.test(key)));
  const path = Object.entries(env).find(([key]) => key.toUpperCase() === 'PATH')?.[1] ?? '';
  for (const key of Object.keys(env)) if (key.toUpperCase() === 'PATH') delete env[key];
  return { ...env, PATH: [join(root, 'node_modules/.bin'), dirname(process.execPath), path].join(delimiter),
    HOME: join(root, 'native-install-home'), USERPROFILE: join(root, 'native-install-home'),
    XDG_CONFIG_HOME: join(root, 'config'), XDG_CACHE_HOME: join(root, 'cache'),
    APPDATA: join(root, 'appdata'), LOCALAPPDATA: join(root, 'localappdata'),
    DSH_HOME: join(root, 'home'), DSH_AGENTS_HOME: join(root, 'agents'), DSH_TELEMETRY_DISABLED: '1',
    npm_config_cache: join(root, 'npm-cache'), npm_config_userconfig: join(root, 'empty.npmrc'),
    npm_config_logs_dir: join(root, 'logs/npm'),
    npm_config_globalconfig: join(root, 'empty-global.npmrc'), CI: 'true' };
}

async function findNpm() {
  const candidates = [process.env.npm_execpath,
    join(dirname(process.execPath), 'node_modules/npm/bin/npm-cli.js'),
    join(dirname(process.execPath), '../lib/node_modules/npm/bin/npm-cli.js')];
  for (const candidate of candidates) {
    if (!candidate || !candidate.endsWith('npm-cli.js')) continue;
    try { return await realpath(candidate); } catch { /* Try the next Node installation layout. */ }
  }
  throw new Error('Cannot locate npm-cli.js alongside Node. Run with a Node installation that includes npm.');
}

/** Rebuild only the fresh isolated application shell; dependency files stay untouched. */
async function buildApplicationShell(root, installManifest) {
  const started = Date.now();
  for (const directory of ['home', 'native-install-home', 'agents', 'workspace', 'logs']) {
    await mkdir(join(root, directory), { mode: 0o700 });
  }
  for (const name of ['empty.npmrc', 'empty-global.npmrc']) {
    await writeFile(join(root, name), '', { mode: 0o600 });
  }
  await writeFile(join(root, 'package.json'), JSON.stringify(installManifest));
  return Date.now() - started;
}

async function main() {
  const { values } = parseArgs({ options: {
    'dependency-cache': { type: 'string' }, 'dependency-store': { type: 'string' },
    'dependency-key': { type: 'boolean' },
    'dsh-version': { type: 'string', default: '0.2.0-rc.2' }, artifact: { type: 'string' },
    report: { type: 'string' }, help: { type: 'boolean' },
    'cordis-family': { type: 'string', default: 'fresh' }, scenario: { type: 'string', default: 'smoke' },
  } });
  const spec = dependencySpec({ dshVersion: values['dsh-version'], cordisFamily: values['cordis-family'] });
  const key = dependencyCacheKey(spec);
  if (values['dependency-key']) {
    console.log(key);
    return;
  }
  if (values.help) {
    console.log('node scripts/smoke-native-host.mjs --artifact <candidate.tgz|directory> --report <summary.json> [--dependency-cache <temporary-directory>] [--dependency-store <temporary-directory>] [--dependency-key] [--scenario smoke|skill-toggle|skill-toggle-watch-off] [--cordis-family fresh|retained] [--dsh-version <exact-release-at-or-above-0.2.0-rc.2>]');
    return;
  }
  if (!values.artifact || !values.report) throw new Error('Specify --artifact and --report; see --help.');
  const probes = scenarioProbes(values.scenario);
  const dshVersion = selectDshVersion(values['dsh-version'], values['cordis-family']);
  assertHostNodeVersion(dshVersion);
  const installManifest = hostInstallManifest(values['cordis-family']);
  const artifact = await selectTarball(values.artifact);
  const npm = await findNpm();
  const reportFile = resolve(values.report);
  await mkdir(dirname(reportFile), { recursive: true });
  const root = await mkdtemp(join(tmpdir(), 'skillhub-native-smoke-'));
  const env = isolatedEnvironment(root);
  const cache = values['dependency-cache'] ? await prepareDependencyCache(values['dependency-cache']) : undefined;
  const store = values['dependency-store'] ? await prepareDependencyStore(values['dependency-store']) : undefined;
  const paths = cache ? dependencyArchivePaths(cache.path, key) : undefined;
  const abort = new AbortController();
  const stop = () => abort.abort();
  process.once('SIGINT', stop);
  process.once('SIGTERM', stop);
  const preparation = { cacheMode: !cache ? (store ? 'dependency-store' : 'isolated')
    : store ? 'dependency-archive+store' : 'dependency-archive',
  dependencyKey: key, dependencySource: 'install', cachePopulated: false,
  elapsedMs: 0, phases: { shellMs: 0, dependencyMs: 0, dependency: {}, linkMs: 0,
    initializeWebMs: 0, installCandidateMs: 0, probesMs: {} }, archive: null };
  const summary = { passed: false, platform: process.platform, node: process.versions.node,
    scenario: values.scenario, dsh: dshVersion, pnpm: PNPM_VERSION, cordisFamily: values['cordis-family'],
    artifactSha256: createHash('sha256').update(await readFile(artifact)).digest('hex'),
    modelCalled: false, probes: [], preparation, stage: 'prepare-dependency' };
  const run = (name, args, timeoutMs = 300000) => runBounded(args, { cwd: join(root, 'workspace'), env,
    log: join(root, 'logs', name + '.log'), timeoutMs, signal: abort.signal });
  const preparationStarted = Date.now();
  try {
    preparation.phases.shellMs = await buildApplicationShell(root, installManifest);
    const storeRoot = store ? join(store, key) : undefined;
    const dependencyRoot = storeRoot ?? root;
    // Build a Host artifact inside the dependency layer before linking it to the shell.
    if (storeRoot) await mkdir(storeRoot, { recursive: true, mode: 0o700 });
    const storeManifest = storeRoot ? await readStoreManifest(storeRoot, key, spec) : null;
    let archiveManifest = cache ? await readDependencyManifest(paths.manifest, key, spec) : null;
    if (archiveManifest && await sha256File(paths.archive) !== archiveManifest.sha256) archiveManifest = null;
    const dependencyStarted = Date.now();
    if (storeManifest) {
      // DSH version and dependency tree unchanged: skip unpack and re-archiving entirely.
      preparation.dependencySource = 'store';
      preparation.phases.dependency.storeLookupMs = Date.now() - dependencyStarted;
      preparation.phases.dependencyMs = Date.now() - dependencyStarted;
    } else if (archiveManifest) {
      preparation.cachePopulated = true;
      const unpackStarted = Date.now();
      await extractDependencyArchive(paths.archive, archiveManifest, join(dependencyRoot, 'node_modules'));
      preparation.phases.dependency = { archiveVerifyMs: unpackStarted - dependencyStarted,
        archiveExtractMs: Date.now() - unpackStarted };
      preparation.dependencySource = 'archive';
      preparation.archive = { archiveBytes: archiveManifest.size, sha256: archiveManifest.sha256,
        entryCount: archiveManifest.entryCount };
      if (storeRoot) await writeDependencyManifest(join(storeRoot, 'manifest.json'), archiveManifest);
      preparation.phases.dependencyMs = Date.now() - dependencyStarted;
    } else {
      await writeFile(join(dependencyRoot, 'package.json'), JSON.stringify(installManifest));
      const installStarted = Date.now();
      try {
        await run('install-host', [npm, ...spec.npmArgs, '--prefix', dependencyRoot,
          `@deepseek-ai/dsh@${dshVersion}`, `pnpm@${PNPM_VERSION}`], 600000);
      } finally {
        const installLog = await readPreparationLog(join(root, 'logs/install-host.log'));
        preparation.npm = summarizeNpmPreparation(installLog.text, installLog.truncated);
        preparation.observedCodes = knownHostFailureCodes(installLog.text);
        preparation.phases.dependency.npmInstallMs = Date.now() - installStarted;
      }
      if (cache) {
        const packStarted = Date.now();
        const packed = await packDependencyTree(join(dependencyRoot, 'node_modules'), paths.archive);
        await writeDependencyManifest(paths.manifest, { key, spec, ...packed, createdAt: new Date().toISOString() });
        preparation.phases.dependency.archivePackMs = Date.now() - packStarted;
        preparation.archive = { archiveBytes: packed.size, sha256: packed.sha256, entryCount: packed.entryCount };
      }
      if (storeRoot) {
        await writeDependencyManifest(join(storeRoot, 'manifest.json'), { key, spec,
          storedAt: new Date().toISOString() });
      }
      preparation.dependencySource = 'install';
      preparation.phases.dependencyMs = Date.now() - dependencyStarted;
    }
    const linkStarted = Date.now();
    if (storeRoot) await linkDependencyTree(join(storeRoot, 'node_modules'), root);
    preparation.phases.linkMs = Date.now() - linkStarted;
    const dsh = join(root, 'node_modules/@deepseek-ai/dsh/lib/bin.js');
    await access(dsh);
    summary.stage = 'initialize-web';
    const webStarted = Date.now();
    await run(summary.stage, [dsh, '--profile', 'skillhub-m0', '--from-default-profile', 'web', '--dump-config']);
    preparation.phases.initializeWebMs = Date.now() - webStarted;
    summary.stage = 'install-candidate';
    const candidateStarted = Date.now();
    // npm's root overrides do not propagate into the profile's separate pnpm project.
    // Keep the retained fixture coherent even if a future profile enables peer auto-install.
    if (values['cordis-family'] === 'retained') {
      const profileManifestPath = join(root, 'home/profiles/skillhub-m0/package.json');
      const profileManifest = JSON.parse(await readFile(profileManifestPath, 'utf8'));
      await writeFile(profileManifestPath, JSON.stringify(profileInstallManifest(profileManifest, 'retained'), null, 2) + '\n');
    }
    await run(summary.stage, [dsh, 'plugin', '--profile', 'skillhub-m0', 'add', artifact, '--ignore-scripts']);
    const manifest = JSON.parse(await readFile(join(root, 'home/profiles/skillhub-m0/node_modules/@scb/dshhub-dsh/package.json'), 'utf8'));
    if (manifest.name !== '@scb/dshhub-dsh') throw new Error('Unexpected installed candidate identity.');
    preparation.phases.installCandidateMs = Date.now() - candidateStarted;
    const probeScript = fileURLToPath(new URL('./probe-host.mjs', import.meta.url));
    for (const probe of probes) {
      summary.stage = probe;
      const probeStarted = Date.now();
      await run(probe, [probeScript, '--root', root, '--probe', probe], 150000);
      preparation.phases.probesMs[probe] = Date.now() - probeStarted;
      const lines = (await readFile(join(root, 'logs', probe + '.log'), 'utf8')).trim().split('\n');
      const result = JSON.parse(lines.at(-1));
      if (result.passed !== true || result.probe !== probe) throw new Error('Probe did not provide a successful result.');
      if (probe === 'runtime-baseline') {
        const detail = JSON.parse(await readFile(result.report, 'utf8'));
        const resolved = Object.fromEntries(detail.initial.host.map(pkg => [pkg.name, pkg.version]));
        summary.cordisPackages = Object.fromEntries(Object.keys(retainedCordisFamily).map(name => [name, resolved[name]]));
        if (values['cordis-family'] === 'retained' && Object.entries(retainedCordisFamily).some(([name, version]) => resolved[name] !== version)) {
          throw new Error('Retained Cordis family was not exercised.');
        }
      }
      summary.probes.push({ name: probe, passed: true });
    }
    summary.stage = 'complete';
    summary.passed = true;
  } catch (error) {
    summary.failure = ['SPAWN_FAILED', 'DEADLINE_OR_CANCELLED', 'PROCESS_FAILED', 'CLEANUP_DEADLINE'].includes(error.code)
      ? error.code : 'INVALID_RESULT';
    if (probes.includes(summary.stage)) {
      const log = await readFile(join(root, 'logs', summary.stage + '.log'), 'utf8').catch(() => '');
      summary.probeFailure = safeProbeFailure(log, summary.stage);
    }
    process.exitCode = 1;
  } finally {
    preparation.elapsedMs = Date.now() - preparationStarted;
    process.removeListener('SIGINT', stop);
    process.removeListener('SIGTERM', stop);
    // Only this fixed schema is suitable for upload. The temporary root contains private Host logs.
    await writeFile(reportFile, JSON.stringify(summary, null, 2) + '\n');
    console.log(JSON.stringify(summary));
    if (!summary.passed) console.error(`Private diagnostics retained locally: ${join(root, 'logs')}`);
  }
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main().catch(() => { console.error('Invalid smoke setup; use --help and verify the local artifact and Node/npm installation.'); process.exitCode = 1; });
}
