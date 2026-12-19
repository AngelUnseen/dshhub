package com.scb.dshhub.domain.plugin;

/**
 * 技能侧八个共同状态，加上插件独有的两档：内部代发（{@code PUBLISHING}）与代发失败
 * （{@code PUBLISH_FAILED}）。
 *
 * <p>平台不构建插件包，因此没有「构建中 / 构建失败」两态：作者上传的字节必须已经是构建产物，
 * 源码树在受理门禁就被拒（见 {@code docs/28-plugin-build-and-publish.md}）。
 */
public enum PluginVersionStatus {
    DRAFT,
    SCANNING,
    SCAN_FAILED,
    UPLOADED,
    PENDING_REVIEW,
    PUBLISHING,
    PUBLISH_FAILED,
    PUBLISHED,
    REJECTED,
    YANKED
}
