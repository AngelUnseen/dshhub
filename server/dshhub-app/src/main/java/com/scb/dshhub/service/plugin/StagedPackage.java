package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 物化结果：暂存 tarball 的本地路径、对象键、sha512 与包元数据。
 *
 * <p>{@code tarballPath} 同时用于扫描与（上传型来源的）代发，这是"被扫字节 = 被发字节"
 * 的物理保证：两处拿到的是同一个文件，不是两次下载。Git 来源额外携带版本指纹，
 * 供落版本行与 {@code git+{url}#{commit}} 扫描 spec 使用。
 */
public record StagedPackage(Long versionId,
                            String packageName,
                            String version,
                            PluginSourceType sourceType,
                            PluginSubmitSource submissionSource,
                            Path tarballPath,
                            String stagedTarballKey,
                            long sizeBytes,
                            String sha512,
                            String enginesDsh,
                            String readmeSnapshot,
                            Map<String, Object> metadataSnapshot,
                            byte[] iconBytes,
                            String iconExtension,
                            String iconContentType,
                            String gitUrl,
                            String gitCommit,
                            String gitBranch,
                            Instant gitResolvedAt) {

    public StagedPackage {
        // 快照里允许出现 null 值（未填写的展示覆盖值就是 null），Map.copyOf 会直接拒绝，
        // 因此用保序的不可变副本，同时保持写入侧的键序稳定。
        metadataSnapshot = metadataSnapshot == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(metadataSnapshot));
        boolean anyGit = gitUrl != null || gitCommit != null || gitBranch != null || gitResolvedAt != null;
        if (anyGit && (gitUrl == null || gitCommit == null || gitBranch == null || gitResolvedAt == null)) {
            throw new IllegalArgumentException("git fingerprint fields must be supplied together");
        }
    }

    /** 兼容既有 npm / zip / folder 调用方（无 Git 指纹）。 */
    public StagedPackage(Long versionId, String packageName, String version,
                         PluginSourceType sourceType, PluginSubmitSource submissionSource,
                         Path tarballPath, String stagedTarballKey, long sizeBytes, String sha512,
                         String enginesDsh, String readmeSnapshot, Map<String, Object> metadataSnapshot,
                         byte[] iconBytes, String iconExtension, String iconContentType) {
        this(versionId, packageName, version, sourceType, submissionSource, tarballPath,
                stagedTarballKey, sizeBytes, sha512, enginesDsh, readmeSnapshot, metadataSnapshot,
                iconBytes, iconExtension, iconContentType, null, null, null, null);
    }

    public boolean hasIcon() {
        return iconBytes != null && iconBytes.length > 0;
    }

    public boolean hasGitRef() {
        return gitCommit != null;
    }

    public GitResolvedRef gitRef() {
        return hasGitRef() ? new GitResolvedRef(gitBranch, gitCommit, gitResolvedAt) : null;
    }
}
