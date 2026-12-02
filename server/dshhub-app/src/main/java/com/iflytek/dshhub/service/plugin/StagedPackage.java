package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.plugin.GitResolvedRef;
import com.iflytek.dshhub.domain.plugin.PluginSourceType;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

/**
 * 物化结果：暂存 tarball 的本地路径、对象键、sha512 与包元数据。
 *
 * <p>{@code tarballPath} 同时用于扫描与（上传型来源的）代发，这是"被扫字节 = 被发字节"
 * 的物理保证：两处拿到的是同一个文件，不是两次下载。Git 来源额外携带版本指纹，
 * 供落版本行与 {@code git+{url}#{commit}} 扫描 spec 使用。
 */
public record StagedPackage(Long submissionId,
                            String packageName,
                            String version,
                            PluginSourceType sourceType,
                            PluginSubmissionSource submissionSource,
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
        metadataSnapshot = metadataSnapshot == null ? Map.of() : Map.copyOf(metadataSnapshot);
        boolean anyGit = gitUrl != null || gitCommit != null || gitBranch != null || gitResolvedAt != null;
        if (anyGit && (gitUrl == null || gitCommit == null || gitBranch == null || gitResolvedAt == null)) {
            throw new IllegalArgumentException("git fingerprint fields must be supplied together");
        }
    }

    /** 兼容既有 npm / zip / folder 调用方（无 Git 指纹）。 */
    public StagedPackage(Long submissionId, String packageName, String version,
                         PluginSourceType sourceType, PluginSubmissionSource submissionSource,
                         Path tarballPath, String stagedTarballKey, long sizeBytes, String sha512,
                         String enginesDsh, String readmeSnapshot, Map<String, Object> metadataSnapshot,
                         byte[] iconBytes, String iconExtension, String iconContentType) {
        this(submissionId, packageName, version, sourceType, submissionSource, tarballPath,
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
