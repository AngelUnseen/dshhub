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

For a built version the artifact recorded on the version MUST be the built tarball, normalized by the same normalizer used for every other source. Scanning and publication MUST both read that one tarball, and its checksum MUST be verified before each of them.

- The artifact MUST be stored as a whole tarball only; it MUST NOT be expanded into per-file rows or per-file objects.
- `plugin_file` MUST describe the bytes the author submitted: the source tree for a built version, the submitted package otherwise.
- File counts and sizes reported for the version MUST describe the built artifact, not the source tree.

#### Scenario: Scan and publish read the built artifact
- **WHEN** a built version is scanned and later published
- **THEN** the scanner and the registry both receive the tarball recorded on the version, and the recorded checksum matches it.

#### Scenario: Artifact is not expanded into member files
- **WHEN** a built version is accepted
- **THEN** `plugin_file` contains the submitted source files, and the built output exists only as the recorded tarball.

#### Scenario: Re-release uses the artifact, not the member files
- **WHEN** a built version is re-released at a new version number
- **THEN** the new package is produced from the recorded artifact tarball, so it still contains the built output.

### Requirement: The file browser identifies a source tree by its content

The identity exposed by the file listing MUST be a fingerprint of the listed files (path plus per-file digest, order-independent), not the digest of the compressed artifact.

- Identical source content MUST produce the same fingerprint, regardless of how it was packed or how many times the artifact was rebuilt.
- The listing response MUST NOT claim a whole-package digest that does not correspond to the files it lists.

#### Scenario: Rebuilding the artifact does not invalidate the listing
- **WHEN** a version is rebuilt and its artifact digest changes while the source is unchanged
- **THEN** the file listing fingerprint stays the same and cached listings remain valid.

#### Scenario: Edited source changes the fingerprint
- **WHEN** any listed file's content changes
- **THEN** the fingerprint changes.

### Requirement: Build failures are classified and explain themselves

A build outcome MUST be either retryable or terminal. Deterministic outcomes — unsupported package manager, install or build script non-zero exit, packaging failure, output exceeding publication limits, built manifest disagreeing with the accepted name or version, built package still missing its declared entry — MUST terminate the version with a reason that names the cause in author-facing terms and leaks no container path.

- Terminal outcomes MUST carry a stable code plus one already-localized author-facing sentence; the reason is per-package (which entry is missing, which package manager is unsupported), so the surface MUST NOT replace it with a generic code-to-copy mapping.
- Retryable outcomes MUST NOT burn the version: the version stays `BUILDING` until the attempt budget is exhausted.

#### Scenario: Build script fails
- **WHEN** the build script exits non-zero
- **THEN** the version becomes `BUILD_FAILED` and the failure reason states that the build script failed, without any container filesystem path.

#### Scenario: Build output still misses the entry
- **WHEN** the build succeeds but the produced package still lacks the declared entry file
- **THEN** the version becomes `BUILD_FAILED` and the reason names the missing entry.

#### Scenario: Built manifest disagrees with the accepted coordinates
- **WHEN** the built package's `name` or `version` differs from the accepted coordinates
- **THEN** the version becomes `BUILD_FAILED` and the reason states the mismatch.

### Requirement: Build state and its retry live with the version's lifecycle controls

A built version's build state MUST be surfaced where that version's lifecycle is managed — the same surface that reports the current public version and the version awaiting review — together with the recorded failure reason, and the retry action MUST be offered there rather than in a build-specific panel or the scan summary.

- A version whose build is running MUST be shown as building, not as awaiting review and not as having no pending version.
- A version whose build failed MUST show the recorded reason and MUST offer a single retry action, gated by the same permission that manages the plugin's lifecycle.
- Scan retry MUST NOT be offered as the remedy for a build failure: rebuilding and rescanning are different failures.

#### Scenario: Owner sees a failed build in the lifecycle card
- **WHEN** the owner opens the plugin detail page for a version in `BUILD_FAILED`
- **THEN** the lifecycle card reports the build failure with its reason and offers retry build, and the version is not presented as awaiting review.

#### Scenario: Retry build returns the version to building
- **WHEN** the owner triggers retry build from the lifecycle card
- **THEN** the version returns to `BUILDING` and the state shown in that same card follows it.

#### Scenario: A building version is not shown as having no pending version
- **WHEN** the owner opens the plugin detail page for a version in `BUILDING`
- **THEN** the lifecycle card shows that version as building rather than reporting that there is no pending version.

#### Scenario: Readers see no build controls
- **WHEN** a user without lifecycle management permission views the plugin
- **THEN** no build state and no retry action are offered to them.

### Requirement: No version stays in BUILDING indefinitely

A claimed build MUST hold a lease. An expired lease MUST make the task claimable again, and the task MUST have a bounded attempt budget after which the version becomes `BUILD_FAILED`.

#### Scenario: Worker crash during a build
- **WHEN** the process that claimed a build task stops before completing it
- **THEN** the task becomes claimable again after the lease expires, and a later attempt resumes it without rebuilding if the artifact was already written.

#### Scenario: Builder is permanently down
- **WHEN** every attempt fails with a retryable classification until the budget is exhausted
- **THEN** the version becomes `BUILD_FAILED` with a reason stating the build service was unavailable.

### Requirement: Stored bytes follow the version lifecycle

Every object written for a version MUST be removable together with that version: the artifact tarball, the submitted member files, and any retained source snapshot.

- An artifact MUST remain available while the version can still be re-released or published.
- An artifact for a version that never reached publication MAY be reclaimed after a retention period; reclaiming it MUST clear the recorded artifact reference rather than leave it pointing at missing bytes, and MUST keep the submitted file records.

#### Scenario: Deleting a built version
- **WHEN** a version that was built on the server is deleted
- **THEN** its artifact tarball, its submitted member files and its retained source snapshot are all removed.

#### Scenario: Failed build is retried after reclamation
- **WHEN** the artifact of a never-published version has been reclaimed and the author retries the build
- **THEN** the source snapshot is reconstructed from the submitted file records and the build runs normally.
