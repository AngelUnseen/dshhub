package com.scb.dshhub.dto;

/**
 * 插件生命周期版本快照，字段与技能侧 {@link SkillLifecycleVersionResponse} 同形。
 *
 * <p>插件摘要（市场卡片 / 「我的插件」）与插件详情共用这一个类来下发「当前已上架版本」，
 * 不再各自内嵌一个只有本响应知道的私有记录。字段口径与技能侧逐一对齐：
 * {@code id} / {@code version} / {@code status} 三件套是前端判重、判态的唯一依据；
 * {@code displayName} / {@code summary} 是<b>版本级</b>元数据快照，插件版本目前不落独立快照，
 * 因此恒为 {@code null}（保留字段只为与技能侧同形，前端不得据此判断版本是否存在）。
 *
 * @param id 版本 id
 * @param version 版本号
 * @param status 版本状态（{@code DRAFT} / {@code SCANNING} / {@code SCAN_FAILED} / {@code UPLOADED} /
 *               {@code PENDING_REVIEW} / {@code PUBLISHING} / {@code PUBLISH_FAILED} / {@code PUBLISHED} /
 *               {@code REJECTED} / {@code YANKED}）；与技能侧同为字符串，契约不绑定领域枚举
 * @param displayName 版本级展示名快照；插件版本无此快照，恒为 {@code null}
 * @param summary 版本级一句话简介快照；插件版本无此快照，恒为 {@code null}
 * @param publishAttempt 上架代发尝试次数；<b>仅 owner 视角填充</b>，公共读恒为 {@code null}
 * @param publishError 上架代发最后一次失败原因；<b>仅 owner 视角填充</b>，公共读恒为 {@code null}
 * @param buildAttempt 服务端构建尝试次数；<b>仅 owner 视角填充</b>，公共读恒为 {@code null}
 * @param buildError 服务端构建最后一次失败原因；<b>仅 owner 视角填充</b>，公共读恒为 {@code null}
 */
public record PluginLifecycleVersionResponse(
        Long id,
        String version,
        String status,
        String displayName,
        String summary,
        Integer publishAttempt,
        String publishError,
        Integer buildAttempt,
        String buildError
) {
    public PluginLifecycleVersionResponse(Long id, String version, String status) {
        this(id, version, status, null, null, null, null, null, null);
    }

    public PluginLifecycleVersionResponse(Long id, String version, String status,
                                          String displayName, String summary,
                                          Integer publishAttempt, String publishError) {
        this(id, version, status, displayName, summary, publishAttempt, publishError, null, null);
    }

    /**
     * 公共读投影：发布失败字段一律置空。
     *
     * <p>这两个字段此前只由已删除的 {@code /versions/{id}/progress} 下发，且只对 owner 开放——
     * 失败原因可能包含私服返回的包名与状态码，属于操作者视角的信息，不是市场信息。
     * 把它们挂到详情响应上时，必须保持同一条口径，否则「删掉一个 owner-only 端点」
     * 会顺手把 owner-only 信息变成公开字段。构建失败原因同理：它包含容器内的脚本输出片段。
     */
    public static PluginLifecycleVersionResponse publicView(Long id, String version, String status,
                                                           String displayName, String summary) {
        return new PluginLifecycleVersionResponse(id, version, status, displayName, summary, null,
                null, null, null);
    }
}
