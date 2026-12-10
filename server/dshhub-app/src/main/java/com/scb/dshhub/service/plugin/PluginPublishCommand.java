package com.scb.dshhub.service.plugin;

import java.util.List;

/**
 * 受理命令：{@code POST /plugins/{ns}/publish} 的请求体翻译。
 *
 * <p>只有七个字段，且<b>没有任何包坐标</b>：包名、版本、sha512、来源全部来自预检行。
 * 客户端即便夹带 {@code packageName} / {@code version}，也进不到这里——
 * 这是「受理只读预检冻结值」在类型上的保证，而不是运行期的一次字段校验。
 *
 * <p>展示三项（{@code displayName} / {@code shortDescription} / {@code overview}）是用户输入，
 * 与包坐标是两条独立来源：它们只影响市场里的标题与简介，不参与任何一致性校验。
 * 传 {@code null} 表示「沿用包内自带值」，不是「清空」。
 *
 * @param fileId             预检返回的裸对象键，原样回传
 * @param visibility         可见范围；缺失或非法一律 400，绝不兜底成 PUBLIC
 * @param confirmedWarnings  用户确认过的预检提示码
 * @param displayName        展示名；{@code null} 时回落包内 {@code dsh.displayName} 或包名
 * @param shortDescription   一句话简介；{@code null} 时回落包内 {@code description}
 * @param overview           详细概览（Markdown）；{@code null} 时回落包内 {@code dsh.overview} 或 README
 * @param avatarAction       头像动作；缺失按 {@link AvatarAction#KEEP} 处理（与技能侧同口径）
 * @param avatarUploadId     {@code REPLACE} 时必填的头像暂存 id
 */
public record PluginPublishCommand(String namespaceSlug,
                                   String fileId,
                                   String visibility,
                                   List<String> confirmedWarnings,
                                   String displayName,
                                   String shortDescription,
                                   String overview,
                                   AvatarAction avatarAction,
                                   String avatarUploadId) {

    /** 插件发布页只提供「沿用/替换」：新增时没有移除按钮，与技能新增页一致。 */
    public enum AvatarAction {
        KEEP, REPLACE
    }

    public PluginPublishCommand {
        confirmedWarnings = confirmedWarnings == null ? List.of() : List.copyOf(confirmedWarnings);
        avatarAction = avatarAction == null ? AvatarAction.KEEP : avatarAction;
    }

    /** 未带展示字段的旧调用方（含测试）用这个工厂，语义等同「全部沿用包内值、头像不变」。 */
    public static PluginPublishCommand of(String namespaceSlug, String fileId, String visibility,
                                          List<String> confirmedWarnings) {
        return new PluginPublishCommand(namespaceSlug, fileId, visibility, confirmedWarnings,
                null, null, null, AvatarAction.KEEP, null);
    }
}
