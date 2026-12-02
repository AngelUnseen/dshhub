package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.plugin.ArchiveLimits;
import com.iflytek.dshhub.domain.plugin.GitCloneUrl;
import com.iflytek.dshhub.domain.plugin.GitErrors;
import com.iflytek.dshhub.domain.plugin.GitResolvedRef;
import com.iflytek.dshhub.domain.plugin.GitSourceConfig;
import com.iflytek.dshhub.domain.plugin.GitSourceResolver;
import com.iflytek.dshhub.domain.plugin.NpmRegistryPort;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginErrorGuidance;
import com.iflytek.dshhub.domain.plugin.PluginMarketContract;
import com.iflytek.dshhub.domain.plugin.PluginPackageInspection;
import com.iflytek.dshhub.domain.plugin.PluginPackageInspector;
import com.iflytek.dshhub.domain.plugin.PluginSourceType;
import com.iflytek.dshhub.domain.plugin.PluginSubmission;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionPayload;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import com.iflytek.dshhub.domain.plugin.TarballRef;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.iflytek.dshhub.infra.plugin.archive.PackageArchive;
import com.iflytek.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.iflytek.dshhub.infra.plugin.git.GitTreeReader;
import com.iflytek.dshhub.storage.ObjectStorageService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 提交物化（design §4.2 的 {@code PluginPackageMaterializer}）。
 *
 * <p>三条来源路径的差别只有"字节从哪来"：
 * <ul>
 *   <li><b>npm</b>：按提交快照里<b>已冻结</b>的版本下载 tarball（绝不重新 {@code resolveLatest}）；</li>
 *   <li><b>zip / folder</b>：受理时已规范化为 tarball 并写入暂存区，这里取回同一份字节并复核 sha512；</li>
 *   <li><b>git</b>：默认分支 HEAD → {@code depth=1} 浅克隆 → 根目录 {@code dsh.bundle} 校验 →
 *       规范化为同一份 tarball 并写入暂存区，供扫描与索引复用；不调用 {@code NpmRegistryPort.publish}。</li>
 * </ul>
 * 三条路径最终都做同一件事：解析 {@code package.json}、复核包名/版本与声明一致、
 * 校验包内声明的图标。任一条不通过即终态，绝不放行一个"看起来对"的包。
 */
public class PluginPackageMaterializer {

    private static final Logger log = LoggerFactory.getLogger(PluginPackageMaterializer.class);
    private static final Duration GIT_CLONE_BUDGET = Duration.ofSeconds(60);

    private final NpmRegistryPort npmRegistry;
    private final ObjectStorageService objectStorage;
    private final TarGzPackageReader tarGzPackageReader;
    private final PluginPackageInspector inspector;
    private final ArchiveLimits archiveLimits;
    private final String internalRegistryUrl;
    private final Path workRoot;
    private final GitSourceResolver gitResolver;
    private final GitSourceConfig gitConfig;
    private final NpmTarballNormalizer tarballNormalizerBean = new NpmTarballNormalizer();

    /** 既有 npm / zip / folder 调用方（含既有单测）保留原构造器形状。 */
    public PluginPackageMaterializer(NpmRegistryPort npmRegistry,
                                     ObjectStorageService objectStorage,
                                     TarGzPackageReader tarGzPackageReader,
                                     PluginPackageInspector inspector,
                                     ArchiveLimits archiveLimits,
                                     String internalRegistryUrl,
                                     Path workRoot) {
        this(npmRegistry, objectStorage, tarGzPackageReader, inspector, archiveLimits,
                internalRegistryUrl, workRoot, null, GitSourceConfig.disabled());
    }

    public PluginPackageMaterializer(NpmRegistryPort npmRegistry,
                                     ObjectStorageService objectStorage,
                                     TarGzPackageReader tarGzPackageReader,
                                     PluginPackageInspector inspector,
                                     ArchiveLimits archiveLimits,
                                     String internalRegistryUrl,
                                     Path workRoot,
                                     GitSourceResolver gitResolver,
                                     GitSourceConfig gitConfig) {
        this.npmRegistry = npmRegistry;
        this.objectStorage = objectStorage;
        this.tarGzPackageReader = tarGzPackageReader;
        this.inspector = inspector;
        this.archiveLimits = archiveLimits;
        this.internalRegistryUrl = internalRegistryUrl == null ? "" : internalRegistryUrl;
        this.workRoot = workRoot;
        this.gitResolver = gitResolver;
        this.gitConfig = gitConfig == null ? GitSourceConfig.disabled() : gitConfig;
    }

    public StagedPackage materialize(PluginSubmission submission) {
        PluginSubmissionSource source = submission.getSource();
        Path workDir = createWorkDir(submission.getId());
        try {
            return switch (source) {
                case NPM -> materializeNpm(submission, workDir);
                case ZIP, FOLDER -> materializeStagedArchive(submission, workDir);
                case GIT -> materializeGit(submission, workDir);
            };
        } catch (RuntimeException e) {
            deleteQuietly(workDir);
            throw e;
        }
    }

    public Path materializeForRescan(PluginSubmission submission,
                                     com.iflytek.dshhub.domain.plugin.PluginVersion version) {
        Path workDir = createWorkDir(submission.getId());
        Path target = workDir.resolve("package.tgz");
        try {
            String frozenKey = version.getTarballKey();
            if (frozenKey != null && objectStorage.exists(frozenKey)) {
                try (InputStream stream = objectStorage.getObject(frozenKey)) {
                    Files.copy(stream, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } else if (version.getGitCommit() != null) {
                GitCloneUrl url = GitCloneUrl.parse(version.getGitUrl(), gitConfig);
                GitResolvedRef ref = new GitResolvedRef(version.getGitBranch(), version.getGitCommit(),
                        version.getGitResolvedAt());
                Path tree = workDir.resolve("tree");
                gitResolver.exportTree(url, ref, tree, GIT_CLONE_BUDGET);
                Files.write(target, tarballNormalizer(GitTreeReader.read(tree, archiveLimits)).bytes());
            } else {
                npmRegistry.downloadTarball(submission.getPackageName(), version.getVersion(), target);
            }
            if (!java.util.Objects.equals(version.getSha512(), sha512Hex(Files.readAllBytes(target)))) {
                throw new IllegalStateException("frozen plugin artifact digest mismatch");
            }
            return target;
        } catch (IOException | RuntimeException failure) {
            cleanup(workDir);
            throw new IllegalStateException("failed to materialize frozen artifact", failure);
        }
    }

    /** 删除某次物化产生的临时目录（无论成功失败都要调，避免泄漏）。 */
    public void cleanup(Path workDir) {
        deleteQuietly(workDir);
    }

    private StagedPackage materializeNpm(PluginSubmission submission, Path workDir) {
        String frozenVersion = PluginSubmissionPayload.resolvedVersion(submission.getSourcePayload())
                .orElseThrow(() -> new IllegalStateException(
                        "npm submission is missing the frozen resolvedVersion"));
        Path target = workDir.resolve("package.tgz");
        TarballRef ref = npmRegistry.downloadTarball(submission.getPackageName(), frozenVersion, target);
        PackageArchive archive = tarGzPackageReader.read(target, archiveLimits);
        PackageArchive.File packageJson = archive.findRootFile("package.json")
                .orElseThrow(() -> new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                        "plugin.error.invalidPackage", Map.of("sourceType", "npm", PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_PACKAGE_JSON.code())));
        PluginPackageInspection inspection = inspector.inspectPackageJson(packageJson.bytes());
        verifyCoordinate(inspection, submission);
        String stagedKey = PluginMarketContract.stagingObjectKey(String.valueOf(submission.getId()));
        upload(stagedKey, target, ref.sizeBytes());
        return staged(submission, inspection, archive, target, stagedKey, ref.sizeBytes(), ref.sha512());
    }

    private StagedPackage materializeStagedArchive(PluginSubmission submission, Path workDir) {
        String stagedKey = submission.getStagedTarballKey();
        if (stagedKey == null || stagedKey.isBlank()) {
            throw new PluginApiException("PLUGIN_FILE_PACKAGE_PURGED", "plugin.error.stagedPackagePurged",
                    Map.of("purgedAt", "", "retentionDays", 0, PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        Path target = workDir.resolve("package.tgz");
        try (InputStream stream = objectStorage.getObject(stagedKey)) {
            Files.copy(stream, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException("failed to fetch the staged package", e);
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(target);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read the staged package", e);
        }
        String sha512 = sha512Hex(bytes);
        String expected = submission.getTarballSha512();
        if (expected != null && !expected.equals(sha512)) {
            throw new PluginApiException("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH",
                    "plugin.error.stagedPackageMismatch",
                    Map.of("submissionId", submission.getId(),
                            "expectedSha512Prefix", prefix(expected),
                            "actualSha512Prefix", prefix(sha512),
                            PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.CONTACT_ADMIN.code()));
        }
        PackageArchive archive = tarGzPackageReader.read(target, archiveLimits);
        PackageArchive.File packageJson = archive.findRootFile("package.json")
                .orElseThrow(() -> new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                        "plugin.error.invalidPackage", Map.of("sourceType", "zip", PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_PACKAGE_JSON.code())));
        PluginPackageInspection inspection = inspector.inspectPackageJson(packageJson.bytes());
        verifyCoordinate(inspection, submission);
        return staged(submission, inspection, archive, target, stagedKey, bytes.length, sha512);
    }

    /**
     * Git 来源物化（design §4.2 / §3.4.1）：只取默认分支最新提交、{@code depth=1} 浅克隆，
     * 之后<b>只</b>校验仓库根目录的 {@code package.json}；没有路径候选、没有自动探测。
     */
    private StagedPackage materializeGit(PluginSubmission submission, Path workDir) {
        if (gitResolver == null || !gitConfig.gitEnabled()) {
            throw GitErrors.unreachable("", "disabled");
        }
        String repositoryUrl = PluginSubmissionPayload.repositoryUrl(submission.getSourcePayload())
                .orElseThrow(() -> new IllegalStateException("git submission is missing its repository url"));
        GitCloneUrl url = GitCloneUrl.parse(repositoryUrl, gitConfig);
        var payload = submission.getSourcePayload();
        GitResolvedRef ref = PluginSubmissionPayload.gitCommit(payload)
                .map(commit -> new GitResolvedRef(PluginSubmissionPayload.gitBranch(payload).orElseThrow(),
                        commit, PluginSubmissionPayload.gitResolvedAt(payload).orElseThrow()))
                .orElseGet(() -> gitResolver.resolve(url));
        Path tree = workDir.resolve("tree");
        gitResolver.exportTree(url, ref, tree, GIT_CLONE_BUDGET);
        PackageArchive archive = GitTreeReader.read(tree, archiveLimits);
        // 精确匹配根目录：find("package.json") 而不是 findRootFile（后者会向下兼容一层目录）。
        PackageArchive.File packageJson = archive.find("package.json")
                .orElse(null);
        PluginPackageInspection inspection;
        try {
            if (packageJson == null) {
                throw GitErrors.packageNotFound(ref.commit());
            }
            inspection = inspector.inspectPackageJson(packageJson.bytes());
        } catch (DomainBadRequestException e) {
            // 缺 dsh.bundle / JSON 非法：调试细节只进日志，用户侧固定一句。
            log.warn("Git repository root package.json failed validation: code={}, commit={}",
                    e.getMessage(), ref.commit());
            throw GitErrors.packageNotFound(ref.commit());
        }
        NpmTarballNormalizer.NormalizedTarball normalized = tarballNormalizer(archive);
        Path target = workDir.resolve("package.tgz");
        try {
            Files.write(target, normalized.bytes());
        } catch (IOException e) {
            throw new IllegalStateException("failed to write the normalized git package", e);
        }
        String stagedKey = PluginMarketContract.stagingObjectKey(String.valueOf(submission.getId()));
        upload(stagedKey, target, normalized.bytes().length);
        return staged(submission, inspection, archive, target, stagedKey,
                normalized.bytes().length, normalized.sha512(),
                url.canonicalUrl(), ref, ref.resolvedAt());
    }

    private NpmTarballNormalizer.NormalizedTarball tarballNormalizer(PackageArchive archive) {
        return tarballNormalizerBean.normalize(archive);
    }

    private StagedPackage staged(PluginSubmission submission, PluginPackageInspection inspection,
                                 PackageArchive archive, Path target, String stagedKey,
                                 long sizeBytes, String sha512) {
        return staged(submission, inspection, archive, target, stagedKey, sizeBytes, sha512,
                null, null, null);
    }

    private StagedPackage staged(PluginSubmission submission, PluginPackageInspection inspection,
                                 PackageArchive archive, Path target, String stagedKey,
                                 long sizeBytes, String sha512, String gitUrl, GitResolvedRef gitRef,
                                 Instant gitResolvedAt) {
        byte[] iconBytes = readIcon(archive, inspection);
        PluginPackageInspection.IconValidation icon = inspection.declaresIcon()
                ? inspector.validateIcon(iconBytes)
                : PluginPackageInspection.IconValidation.absent();
        if (!icon.valid()) {
            throw new PluginApiException("PLUGIN_VALIDATION_ICON_INVALID", "plugin.error.iconInvalid",
                    Map.of("reason", icon.reason(),
                            "actualType", icon.extension() == null ? "" : icon.extension(),
                            "limitBytes", PluginPackageInspector.MAX_ICON_BYTES,
                            PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_PACKAGE_JSON.code()));
        }
        String readme = archive.findReadme()
                .map(file -> inspector.snapshotReadme(new String(file.bytes(), StandardCharsets.UTF_8)))
                .orElse(null);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("name", inspection.packageName());
        metadata.put("version", inspection.version());
        if (inspection.enginesDsh() != null) {
            metadata.put("enginesDsh", inspection.enginesDsh());
        }
        metadata.put("submissionSource", submission.getSource().dbValue());
        PluginSourceType sourceType = submission.getSource() == PluginSubmissionSource.GIT
                ? PluginSourceType.GIT
                : PluginSourceType.NPM;
        return new StagedPackage(submission.getId(), inspection.packageName(), inspection.version(),
                sourceType, submission.getSource(), target, stagedKey, sizeBytes, sha512,
                inspection.enginesDsh(), readme, metadata, iconBytes,
                icon.extension(), icon.contentType(),
                gitUrl, gitRef == null ? null : gitRef.commit(),
                gitRef == null ? null : gitRef.branch(),
                gitRef == null ? null : gitResolvedAt);
    }

    private byte[] readIcon(PackageArchive archive, PluginPackageInspection inspection) {
        if (!inspection.declaresIcon()) {
            return null;
        }
        String declared = inspection.iconPath().replaceAll("^\\./+", "");
        Optional<PackageArchive.File> file = archive.find(declared);
        if (file.isEmpty()) {
            String baseName = declared.substring(declared.lastIndexOf('/') + 1);
            file = archive.findRootFile(baseName);
        }
        return file.map(PackageArchive.File::bytes).orElse(null);
    }

    private void verifyCoordinate(PluginPackageInspection inspection, PluginSubmission submission) {
        if (submission.getSource() == PluginSubmissionSource.GIT) {
            // Git 坐标在物化前还是占位值：worker 在 markScanning 前写回真实 name/version。
            return;
        }
        if (!inspection.packageName().equals(submission.getPackageName())) {
            throw new PluginApiException("PLUGIN_VALIDATION_NAME_MISMATCH",
                    "plugin.error.packageNameMismatch",
                    Map.of("declared", submission.getPackageName(),
                            "expected", inspection.packageName(), PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        if (!inspection.version().equals(submission.getVersion())) {
            throw new PluginApiException("PLUGIN_VALIDATION_VERSION_MISMATCH",
                    "plugin.error.packageNameMismatch",
                    Map.of("declared", submission.getVersion(), "frozen", inspection.version(),
                            PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
    }

    private void upload(String stagedKey, Path tarball, long sizeBytes) {
        try (InputStream stream = Files.newInputStream(tarball)) {
            objectStorage.putObject(stagedKey, stream, sizeBytes, "application/gzip");
        } catch (IOException e) {
            throw new IllegalStateException("failed to stage the plugin tarball", e);
        }
    }

    private Path createWorkDir(Long submissionId) {
        try {
            Files.createDirectories(workRoot);
            return Files.createTempDirectory(workRoot, "submission-" + submissionId + "-");
        } catch (IOException e) {
            throw new IllegalStateException("failed to prepare the materialisation workspace", e);
        }
    }

    private void deleteQuietly(Path directory) {
        if (directory == null) {
            return;
        }
        try {
            if (Files.exists(directory)) {
                try (var paths = Files.walk(directory)) {
                    paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException e) {
                            log.debug("Failed to delete {}: {}", path, e.getMessage());
                        }
                    });
                }
            }
        } catch (IOException e) {
            log.warn("Failed to clean the materialisation workspace: {}", e.getMessage());
        }
    }

    private static String sha512Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            byte[] hash = digest.digest(bytes);
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(String.format("%02x", value & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-512 is required for plugin artifacts", e);
        }
    }

    private static String prefix(String sha512) {
        if (sha512 == null) {
            return "";
        }
        return sha512.substring(0, Math.min(sha512.length(), 16)).toLowerCase(Locale.ROOT);
    }

    /** 上传型来源需要的内部 registry 地址（zip/folder 版本行的 {@code npm_registry}）。 */
    public String internalRegistryUrl() {
        return internalRegistryUrl;
    }
}
