## Purpose

Let an author publish a plugin from source: the platform compiles the package on the server, then scans and distributes the compiled artifact. The build runs in its own container, never inside the application process, and never changes the bytes that were scanned versus the bytes that are published.

## ADDED Requirements

### Requirement: Source trees are always built, built packages are never rebuilt

Before acceptance the system SHALL classify the submitted bytes as either a source tree or an already built package, and SHALL build every source tree — including one that already contains the entry file it declares, so a stale committed build output is never published as-is.

- A source entry (ZIP upload or Git repository) that contains a lockfile MUST be built.
- A source entry without a lockfile whose declared entry file is present MUST be accepted without building.
- A source entry without a lockfile, whose declared entry file is missing and which declares a build script, MUST be built.
- A source entry whose declared entry file is missing and which declares no build script MUST be rejected at acceptance with a message naming the missing entry.
- A package obtained from a registry, and a version re-released from bytes already held by the hub, MUST NOT be built.
- A failed build MUST NOT fall back to the artifact the author submitted.
- When server-side build is disabled, a buildable package MUST be rejected with the same "upload the built package" guidance as today.

#### Scenario: Source tree with a committed build output is rebuilt
- **WHEN** an author submits a source tree that contains a lockfile and already contains the declared entry file
- **THEN** the version is built on the server and the published artifact contains the freshly built output, not the committed one.

#### Scenario: Built package is not rebuilt
- **WHEN** an author uploads a package produced by a package manager's pack command, which carries no lockfile
- **THEN** no build task is created and acceptance behaves exactly as before this capability existed.

#### Scenario: Registry package is not rebuilt
- **WHEN** a version is created from a registry download or re-released from bytes already held by the hub
- **THEN** it is never built, regardless of what its manifest declares.

#### Scenario: Source tree that cannot be built
- **WHEN** an author submits a source tree without a lockfile, with a missing declared entry and no build script
- **THEN** acceptance is rejected with `400` and the message names the missing entry and the command that would produce it.

#### Scenario: Build failure does not fall back
- **WHEN** a build fails for a source tree that happened to contain a valid entry file
- **THEN** the version becomes `BUILD_FAILED` and the submitted artifact is not published in its place.

### Requirement: Builds execute outside the application process

The build MUST run in a separate service reached over HTTP, with its own filesystem, network and resource limits. The application process MUST NOT execute build scripts, package-manager installs, or any other author-supplied command.

#### Scenario: Build host isolation
- **WHEN** a build is started for a version
- **THEN** the application process only performs an HTTP request to the build service and reads bytes back; it does not spawn a subprocess.

#### Scenario: Build service unavailable
- **WHEN** the build service is unreachable
- **THEN** the build attempt is classified as retryable and the version remains `BUILDING` until the retry budget is exhausted.

### Requirement: Build states stay inside the version state machine

`BUILDING` and `BUILD_FAILED` MUST be treated as states in which the version does not exist publicly: it MUST NOT be indexed, downloaded, listed as latest, or published.

#### Scenario: Building version is not public
- **WHEN** a version is `BUILDING`
- **THEN** it does not appear in the public catalog, has no download, and cannot be approved or published.

#### Scenario: Failed build is replaceable
- **WHEN** an author resubmits the same `name@version` while the existing version is `BUILD_FAILED`
- **THEN** the existing version is replaced, as with `DRAFT` and `SCAN_FAILED`.

#### Scenario: Building version is not replaceable
- **WHEN** an author resubmits the same `name@version` while the existing version is `BUILDING`
- **THEN** the request is rejected with the existing version conflict and the current status, and the running build is not disturbed.

### Requirement: Direct publish releases only after a successful build

A version accepted with direct-publish authority MUST NOT be released at acceptance. It MUST be released after the build succeeds, through the same path used by every other publication: internal publication queue, or immediate publication when the source needs no internal publication.

#### Scenario: Direct publish from source waits for the build
- **WHEN** a direct-publish submission requires a build
- **THEN** the version stays `BUILDING` and is not visible until the build succeeds, after which it enters the publication queue and becomes `PUBLISHED` only when publication completes.

#### Scenario: Direct publish build failure
- **WHEN** a direct-publish submission fails to build
- **THEN** the version becomes `BUILD_FAILED`, no publication task exists, and nothing is published.

#### Scenario: Direct publish without a build
- **WHEN** a direct-publish submission does not require a build
- **THEN** it is released at acceptance exactly as before.

### Requirement: Built artifact is the single frozen byte

The artifact written by acceptance for a built version MUST be the built tarball, normalized by the same normalizer used for every other source. Member files, checksum, scanned bytes and published bytes MUST all derive from that one artifact.

#### Scenario: Scan and publish read the built artifact
- **WHEN** a built version is scanned and later published
- **THEN** the scanner and the registry both receive the tarball recorded on the version, and the recorded checksum matches it.

#### Scenario: Source is not a member file
- **WHEN** a built version is accepted
- **THEN** `plugin_file` contains only the built member files, and the source tree is retained separately and is not visible as package content.

### Requirement: Build failures are classified and explain themselves

A build outcome MUST be either retryable or terminal. Deterministic outcomes — unsupported package manager, install or build script non-zero exit, packaging failure, output exceeding publication limits, built manifest disagreeing with the accepted name or version, built package still missing its declared entry — MUST terminate the version with a reason that names the cause in author-facing terms and leaks no container path.

#### Scenario: Build script fails
- **WHEN** the build script exits non-zero
- **THEN** the version becomes `BUILD_FAILED` and the failure reason states that the build script failed, without any container filesystem path.

#### Scenario: Build output still misses the entry
- **WHEN** the build succeeds but the produced package still lacks the declared entry file
- **THEN** the version becomes `BUILD_FAILED` and the reason names the missing entry.

#### Scenario: Built manifest disagrees with the accepted coordinates
- **WHEN** the built package's `name` or `version` differs from the accepted coordinates
- **THEN** the version becomes `BUILD_FAILED` and the reason states the mismatch.

### Requirement: No version stays in BUILDING indefinitely

A claimed build MUST hold a lease. An expired lease MUST make the task claimable again, and the task MUST have a bounded attempt budget after which the version becomes `BUILD_FAILED`.

#### Scenario: Worker crash during a build
- **WHEN** the process that claimed a build task stops before completing it
- **THEN** the task becomes claimable again after the lease expires, and a later attempt resumes it without rebuilding if the artifact was already written.

#### Scenario: Builder is permanently down
- **WHEN** every attempt fails with a retryable classification until the budget is exhausted
- **THEN** the version becomes `BUILD_FAILED` with a reason stating the build service was unavailable.

### Requirement: Source snapshots follow the version lifecycle

The source tarball retained for a build MUST be deleted together with the version's artifacts, so no orphan object survives a version deletion.

#### Scenario: Deleting a built version
- **WHEN** a version that was built on the server is deleted
- **THEN** its package artifact, its member files and its retained source snapshot are all removed.
