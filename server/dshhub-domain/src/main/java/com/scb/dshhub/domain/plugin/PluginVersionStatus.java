package com.scb.dshhub.domain.plugin;

/**
 * 技能侧八个共同状态，加上插件独有的四档：内部代发两档（{@code PUBLISHING} / {@code PUBLISH_FAILED}）
 * 与服务端构建两档（{@code BUILDING} / {@code BUILD_FAILED}）。
 *
 * <p>构建两档都是「尚未对外存在」的位置：不进索引、不生成下载、不参与 latest 指针、不允许被代发。
 * 构建成功后才落到 {@code UPLOADED} / {@code PENDING_REVIEW}，之后与今天的链路逐字相同。
 */
public enum PluginVersionStatus {
    DRAFT,
    /** 服务端正在构建源码树；构建完成前对外不可见，也不可被同坐标重传替换。 */
    BUILDING,
    /** 服务端构建失败；可重试，也可被同坐标重传替换（从未对外存在过）。 */
    BUILD_FAILED,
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
