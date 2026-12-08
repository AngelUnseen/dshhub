package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.preview.PluginPreviewSourceType;
import java.util.Locale;
import java.util.Objects;

/**
 * 预检命令：控制器把 multipart 载荷翻译成它，service 只依赖它。
 *
 * <p>「单一 prepared 类型」指的是：不再像旧提交路径那样按来源分裂成
 * {@code PreparedUpload / PreparedGit / PreparedNpm} 三份，预检产物只有一种形态——
 * 一段已规范化的 tarball 字节加它的坐标。来源差异只体现在 {@link #sourceType()}。
 *
 * <p>{@link #gitUrl()} 可能携带凭据（{@code user:token@host}），因此<b>不实现 toString</b>、
 * 不参与任何日志与审计文本。
 */
public record PluginPreviewCommand(String namespaceSlug,
                                   PluginPreviewSourceType sourceType,
                                   String fileName,
                                   byte[] bytes,
                                   String gitUrl) {

    public PluginPreviewCommand {
        bytes = bytes == null ? null : bytes.clone();
    }

    public static PluginPreviewCommand zip(String namespaceSlug, String fileName, byte[] bytes) {
        return new PluginPreviewCommand(namespaceSlug, PluginPreviewSourceType.ZIP, fileName, bytes, null);
    }

    public static PluginPreviewCommand git(String namespaceSlug, String gitUrl) {
        return new PluginPreviewCommand(namespaceSlug, PluginPreviewSourceType.GIT, null, null, gitUrl);
    }

    @Override
    public byte[] bytes() {
        return bytes == null ? null : bytes.clone();
    }

    public boolean isBlank() {
        return sourceType == PluginPreviewSourceType.GIT
                ? gitUrl == null || gitUrl.isBlank()
                : bytes == null || bytes.length == 0;
    }

    /** 解析 {@code sourceType} 表单值；只接受 {@code zip} / {@code git}。 */
    public static PluginPreviewSourceType parseSourceType(String raw) {
        Objects.requireNonNull(raw, "sourceType");
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return PluginPreviewSourceType.fromDbValue(normalized);
    }
}
