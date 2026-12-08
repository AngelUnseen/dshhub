package com.scb.dshhub.domain.plugin.preview;

import java.time.Duration;

/**
 * 预检行的存活时长（决策定稿 §五）。
 *
 * <p>zip 1h / git 2h：git 侧的用户多一步「在仓库里改版本号再回来」，
 * 给更长的窗口；两者都只影响「多久之后可以回收」，不影响已被版本引用的对象
 * （引用即保留，与 TTL 无关）。
 *
 * <p>默认值写在这里而不只写在 {@code application.yml}：缺配置时必须有一个确定的兜底，
 * 否则清理任务拿到 {@code null} 会直接删掉刚写入的预检行。
 */
public record PluginPreviewConfig(Duration zipTtl, Duration gitTtl) {

    public static final Duration DEFAULT_ZIP_TTL = Duration.ofHours(1);
    public static final Duration DEFAULT_GIT_TTL = Duration.ofHours(2);

    public PluginPreviewConfig {
        zipTtl = normalize(zipTtl, DEFAULT_ZIP_TTL);
        gitTtl = normalize(gitTtl, DEFAULT_GIT_TTL);
    }

    public static PluginPreviewConfig defaults() {
        return new PluginPreviewConfig(DEFAULT_ZIP_TTL, DEFAULT_GIT_TTL);
    }

    /** 某来源的存活时长；{@code null} 按 zip 处理（受理侧已保证来源非空）。 */
    public Duration ttlFor(PluginPreviewSourceType sourceType) {
        return sourceType == PluginPreviewSourceType.GIT ? gitTtl : zipTtl;
    }

    private static Duration normalize(Duration value, Duration fallback) {
        // 非正值会让 expires_at 落在过去，等于写进去就能被回收——按默认值兜底而不是照抄。
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }
}
