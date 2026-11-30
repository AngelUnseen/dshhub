package com.iflytek.dshhub.domain.plugin;

/**
 * 提交时选择的可见范围，逐字写入 {@code plugin.visibility}。
 *
 * <p>刻意没有默认值：漏传必须由同步校验拒绝，不能静默落成 {@link #PUBLIC}（等于“没选就公开”）。
 * 它与“所属空间是否公开”是两个正交维度，共同交给 {@link PluginVisibilityPolicy} 判定。
 */
public enum PluginVisibility {
    PUBLIC,
    NAMESPACE_ONLY,
    PRIVATE
}
