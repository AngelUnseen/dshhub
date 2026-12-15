package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.DomainConflictException;

import com.scb.dshhub.domain.shared.exception.DomainGoneException;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;


import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.metadata.PluginIconValidation;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataJson;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 版本制品的物化：扫描与内部代发都只读受理时冻结、按版本 ID 暂存的同一份字节。
 *
 * <p>四种来源在受理时就已经把「被扫描 / 被分发」的字节写入暂存区并冻结 sha512：
 * npm 下载、Git 克隆树规范化、zip / folder 解包规范化都发生在请求内（见
 * {@code PluginNpmPreflight}、{@code PluginGitPreflight}、{@code PluginSubmitService#prepare}）。
 * 因此这里不再有「按来源重新下载 / 重新克隆」的分支——扫描的字节与被代发的字节是同一个对象，
 * 也是同一个摘要，任何一处都不允许重新解析上游。
 *
 * <p>物化只做三件事：取回暂存字节并复核 sha512、解析 {@code package.json}、复核包名与版本
 * 与版本行一致。任一条不通过即终态，绝不放行一个"看起来对"的包。
 */
@Component
public class PluginPackageMaterializer {

    private static final Logger log = LoggerFactory.getLogger(PluginPackageMaterializer.class);

    private final ObjectStorageService objectStorage;
    private final TarGzPackageReader tarGzPackageReader;
    private final PluginPackageInspector inspector;
    private final PluginMetadataParser metadataParser;
    private final PluginPackageValidator packageValidator;
    private final PluginPublishProperties publishProperties;
    private final Path workRoot;

    /** Spring 装配入口：空 workRoot 回退到 JVM 临时目录下的固定子目录。 */
    @Autowired
    public PluginPackageMaterializer(ObjectStorageService objectStorage,
                                     TarGzPackageReader tarGzPackageReader,
                                     PluginPackageInspector inspector,
                                     PluginMetadataParser metadataParser,
                                     PluginPackageValidator packageValidator,
                                     PluginPublishProperties publishProperties,
                                     @Value("${dshhub.plugin.npm.publish.work-root:}") String workRoot) {
        this(objectStorage, tarGzPackageReader, inspector, metadataParser, packageValidator, publishProperties,
                workRoot == null || workRoot.isBlank()
                        ? Path.of(System.getProperty("java.io.tmpdir"), "dshhub-plugin-staging")
                        : Path.of(workRoot));
    }

    public PluginPackageMaterializer(ObjectStorageService objectStorage,
                                     TarGzPackageReader tarGzPackageReader,
                                     PluginPackageInspector inspector,
                                     PluginMetadataParser metadataParser,
                                     PluginPackageValidator packageValidator,
                                     PluginPublishProperties publishProperties,
                                     Path workRoot) {
        this.objectStorage = objectStorage;
        this.tarGzPackageReader = tarGzPackageReader;
        this.inspector = inspector;
        this.metadataParser = metadataParser;
        this.packageValidator = packageValidator;
        this.publishProperties = publishProperties;
        this.workRoot = workRoot;
    }

    /** Internal publication reads only the accepted version's immutable artifact snapshot. */
    public StagedPackage materializeForPublication(PluginVersion version, String packageName) {
        if (!version.getSubmissionSource().requiresPublication()) {
            throw new IllegalArgumentException("external plugin source needs no internal publication");
        }
        return materializeAcceptedVersion(version, packageName);
    }

    /** Scan the exact artifact frozen by acceptance, including npm and Git sources. */
    public StagedPackage materializeForScan(PluginVersion version, String packageName) {
        return materializeAcceptedVersion(version, packageName);
    }

    private StagedPackage materializeAcceptedVersion(PluginVersion version, String packageName) {
        Path workDir = createWorkDir(version.getId());
        try {
            String stagedKey = version.getTarballKey();
            if (stagedKey == null || stagedKey.isBlank()) {
                throw new DomainGoneException("plugin.error.stagedPackagePurged", "PLUGIN_FILE_PACKAGE_PURGED", Map.of("purgedAt", "", "retentionDays", 0));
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
            if (!sha512.equals(version.getSha512())) {
                throw new DomainConflictException("plugin.error.stagedPackageMismatch", "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", Map.of("versionId", version.getId(),
                                "expectedSha512Prefix", prefix(version.getSha512()),
                                "actualSha512Prefix", prefix(sha512)));
            }
            List<PackageEntry> entries = tarGzPackageReader.read(target, publishProperties);
            PackageEntry packageJson = PackageEntries.findRootFile(entries, "package.json")
                    .orElseThrow(() -> new DomainBadRequestException("plugin.error.invalidPackage", "PLUGIN_VALIDATION_PACKAGE_JSON_MISSING", Map.of("sourceType", version.getSubmissionSource().dbValue())));
            PluginMetadata metadata = metadataParser.parse(packageJson.content());
            // 物化是所有来源（zip / folder / git）的共同出口，这里再拦一次：
            // 预检与受理之间若被绕过，或历史制品的 bundle 无效，都不能进扫描与上架。
            packageValidator.requireValid(entries, metadata);
            if (!packageName.equals(metadata.name()) || !version.getVersion().equals(metadata.version())) {
                throw new DomainConflictException("plugin.error.stagedPackageMismatch", "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", Map.of());
            }
            // Git 指纹只留 commit：分支不入库，物化阶段也不再需要它（制品在受理时已冻结）。
            String gitUrl = version.getSubmissionSource() == PluginSubmitSource.GIT
                    ? version.getGitUrl() : null;
            String gitCommit = version.getSubmissionSource() == PluginSubmitSource.GIT
                    ? version.getGitCommit() : null;
            Instant gitResolvedAt = version.getSubmissionSource() == PluginSubmitSource.GIT
                    ? version.getGitResolvedAt() : null;
            return staged(version.getId(), version.getSubmissionSource(), metadata, entries, target,
                    stagedKey, bytes.length, sha512, gitUrl, gitCommit, gitResolvedAt);
        } catch (RuntimeException e) {
            deleteQuietly(workDir);
            throw e;
        }
    }

    /** 删除某次物化产生的临时目录（无论成功失败都要调，避免泄漏）。 */
    public void cleanup(Path workDir) {
        deleteQuietly(workDir);
    }

    private StagedPackage staged(Long versionId, PluginSubmitSource source,
                                 PluginMetadata metadata, List<PackageEntry> entries,
                                 Path target, String stagedKey, long sizeBytes, String sha512,
                                 String gitUrl, String gitCommit, Instant gitResolvedAt) {
        byte[] iconBytes = readIcon(entries, metadata);
        PluginIconValidation icon = metadata.declaresIcon()
                ? inspector.validateIcon(iconBytes)
                : PluginIconValidation.absent();
        if (!icon.valid()) {
            throw new DomainBadRequestException("plugin.error.iconInvalid", "PLUGIN_VALIDATION_ICON_INVALID", Map.of("reason", icon.reason(),
                            "actualType", icon.extension() == null ? "" : icon.extension(),
                            "limitBytes", PluginPackageInspector.MAX_ICON_BYTES));
        }
        // 与预检共用同一份 README 快照规则：发布页展示的那段正文就是这里落库的正文。
        String readme = PluginPackagePresentation.readme(entries);
        PluginMetadata complete = metadata.withBody(readme);
        String parsedMetadataJson = PluginMetadataJson.toJson(complete);
        PluginSourceType sourceType = source == PluginSubmitSource.GIT
                ? PluginSourceType.GIT
                : PluginSourceType.NPM;
        return new StagedPackage(versionId, complete.name(), complete.version(),
                sourceType, source, target, stagedKey, sizeBytes, sha512,
                complete.enginesDsh(), parsedMetadataJson, iconBytes,
                icon.extension(), icon.contentType(),
                gitUrl, gitCommit, gitResolvedAt);
    }

    private byte[] readIcon(List<PackageEntry> entries, PluginMetadata metadata) {
        if (!metadata.declaresIcon()) {
            return null;
        }
        String declared = metadata.iconPath().replaceAll("^\\./+", "");
        Optional<PackageEntry> file = PackageEntries.find(entries, declared);
        if (file.isEmpty()) {
            String baseName = declared.substring(declared.lastIndexOf('/') + 1);
            file = PackageEntries.findRootFile(entries, baseName);
        }
        return file.map(PackageEntry::content).orElse(null);
    }

    private Path createWorkDir(Long versionId) {
        try {
            Files.createDirectories(workRoot);
            return Files.createTempDirectory(workRoot, "version-" + versionId + "-");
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
}
