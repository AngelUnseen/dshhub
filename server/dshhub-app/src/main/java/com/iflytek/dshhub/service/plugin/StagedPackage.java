package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.plugin.PluginSourceType;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import java.nio.file.Path;
import java.util.Map;

/**
 * 物化结果：暂存 tarball 的本地路径、对象键、sha512 与包元数据。
 *
 * <p>{@code tarballPath} 同时用于扫描与（上传型来源的）代发，这是"被扫字节 = 被发字节"
 * 的物理保证：两处拿到的是同一个文件，不是两次下载。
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
                            String iconContentType) {

    public StagedPackage {
        metadataSnapshot = metadataSnapshot == null ? Map.of() : Map.copyOf(metadataSnapshot);
    }

    public boolean hasIcon() {
        return iconBytes != null && iconBytes.length > 0;
    }
}
