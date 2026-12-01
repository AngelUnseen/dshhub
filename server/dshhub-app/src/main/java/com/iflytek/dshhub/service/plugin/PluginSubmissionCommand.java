package com.iflytek.dshhub.service.plugin;

import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import java.util.Map;

/**
 * 提交受理命令：控制器把 HTTP 载荷翻译成它，service 只依赖它。
 *
 * <p>{@code rawPayload} 保留原始字段名集合，用于"夹带 version / path / 凭据 → 400"的判定
 * （{@code PluginSubmissionFieldContract}）。它<b>只用于字段名检查</b>，不会被持久化，
 * 也不会被日志输出。
 */
public record PluginSubmissionCommand(String namespaceSlug,
                                      String visibility,
                                      String sourceType,
                                      Map<String, Object> rawPayload,
                                      String packageName,
                                      String repositoryUrl,
                                      String uploadedFileName,
                                      byte[] uploadedBytes) {

    public PluginSubmissionCommand {
        rawPayload = rawPayload == null ? Map.of() : Map.copyOf(rawPayload);
    }

    public static PluginSubmissionCommand json(String namespaceSlug, String visibility, String sourceType,
                                               Map<String, Object> rawPayload) {
        Object packageName = rawPayload.get("packageName");
        Object url = rawPayload.get("url");
        return new PluginSubmissionCommand(namespaceSlug, visibility, sourceType, rawPayload,
                packageName == null ? null : String.valueOf(packageName),
                url == null ? null : String.valueOf(url),
                null, null);
    }

    public static PluginSubmissionCommand multipart(String namespaceSlug, String visibility,
                                                    String sourceType, String fileName, byte[] bytes) {
        return new PluginSubmissionCommand(namespaceSlug, visibility, sourceType, Map.of(),
                null, null, fileName, bytes);
    }

    /** 上传型来源（zip / folder）走 multipart，其余走 JSON。 */
    public boolean isUpload() {
        return uploadedBytes != null;
    }

    public long uploadedSize() {
        return uploadedBytes == null ? 0L : uploadedBytes.length;
    }

    public PluginSubmissionSource requireSource() {
        if (sourceType == null || sourceType.isBlank()) {
            throw new IllegalArgumentException("sourceType must not be blank");
        }
        return PluginSubmissionSource.fromDbValue(sourceType.trim().toLowerCase(java.util.Locale.ROOT));
    }
}
