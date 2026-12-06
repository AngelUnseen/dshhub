package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.metadata.PluginPackageInspection;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import java.util.Map;

/**
 * 提交受理命令：控制器把 HTTP 载荷翻译成它，service 只依赖它。
 *
 * <p>{@code rawPayload} 保留原始字段名集合，用于"夹带 version / path / 凭据 → 400"的判定
 * （{@code PluginSubmitFieldContract}）。它<b>只用于字段名检查</b>，不会被持久化，
 * 也不会被日志输出。
 */
public record PluginSubmitCommand(String namespaceSlug,
                                      String visibility,
                                      String sourceType,
                                      Map<String, Object> rawPayload,
                                      String packageName,
                                      String repositoryUrl,
                                      String uploadedFileName,
                                      byte[] uploadedBytes,
                                      PluginGitPreflight.Result preparedGit,
                                      PluginNpmPreflight.Result preparedNpm,
                                      PreparedUpload preparedUpload) {

    public record PreparedUpload(PluginPackageInspection inspection,
                                 NpmTarballNormalizer.NormalizedTarball tarball) {}

    public PluginSubmitCommand {
        rawPayload = rawPayload == null ? Map.of() : Map.copyOf(rawPayload);
    }

    public static PluginSubmitCommand json(String namespaceSlug, String visibility, String sourceType,
                                               Map<String, Object> rawPayload) {
        Object packageName = rawPayload.get("packageName");
        Object url = rawPayload.get("url");
        return new PluginSubmitCommand(namespaceSlug, visibility, sourceType, rawPayload,
                packageName == null ? null : String.valueOf(packageName),
                url == null ? null : String.valueOf(url),
                null, null, null, null, null);
    }

    public static PluginSubmitCommand multipart(String namespaceSlug, String visibility,
                                                    String sourceType, String fileName, byte[] bytes) {
        return new PluginSubmitCommand(namespaceSlug, visibility, sourceType, Map.of(),
                null, null, fileName, bytes, null, null, null);
    }

    public PluginSubmitCommand withPreparedGit(PluginGitPreflight.Result result) {
        return new PluginSubmitCommand(namespaceSlug, visibility, sourceType, rawPayload,
                packageName, repositoryUrl, uploadedFileName, uploadedBytes, result, preparedNpm, preparedUpload);
    }

    public PluginSubmitCommand withPreparedNpm(PluginNpmPreflight.Result result) {
        return new PluginSubmitCommand(namespaceSlug, visibility, sourceType, rawPayload,
                packageName, repositoryUrl, uploadedFileName, uploadedBytes, preparedGit, result, preparedUpload);
    }

    public PluginSubmitCommand withPreparedUpload(PreparedUpload result) {
        return new PluginSubmitCommand(namespaceSlug, visibility, sourceType, rawPayload,
                packageName, repositoryUrl, uploadedFileName, uploadedBytes, preparedGit, preparedNpm, result);
    }

    /** 上传型来源（zip / folder）走 multipart，其余走 JSON。 */
    public boolean isUpload() {
        return uploadedBytes != null;
    }

    public long uploadedSize() {
        return uploadedBytes == null ? 0L : uploadedBytes.length;
    }

    public PluginSubmitSource requireSource() {
        if (sourceType == null || sourceType.isBlank()) {
            throw new IllegalArgumentException("sourceType must not be blank");
        }
        return PluginSubmitSource.fromDbValue(sourceType.trim().toLowerCase(java.util.Locale.ROOT));
    }
}
