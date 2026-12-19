package com.scb.dshhub.dto;

import java.util.List;

/**
 * {@code POST /api/v1|/api/web/plugins/{ns}/publish} 的请求体（决策定稿 §二）。
 *
 * <p>包坐标字段一个都没有：包名、版本、来源、sha512 全部来自预检行。
 * 多带的 {@code packageName} / {@code version} 不会被读取，因此「用请求里的版本盖掉仓库里的版本」
 * 这类问题在类型层面就不存在。
 *
 * <p>展示三项是用户输入，只影响市场里的标题与简介：缺省（{@code null}）表示沿用包内自带值。
 *
 * @param fileId             预检返回的 fileId，原样回传
 * @param visibility         {@code PUBLIC} / {@code NAMESPACE_ONLY} / {@code PRIVATE}
 * @param confirmWarnings    用户确认过的预检提示码；漏确认会被 400 拒绝
 * @param displayName        展示名，最长 200 字
 * @param shortDescription   一句话简介，最长 200 字
 * @param overview           详细概览（Markdown），最长 2 万字
 * @param avatarAction       头像动作（{@code KEEP} / {@code REPLACE}），与技能侧同名字段
 * @param avatarUploadId     {@code REPLACE} 时必填：头像暂存返回的 uploadId
 */
public record PluginPublishRequest(String fileId,
                                   String visibility,
                                   List<String> confirmWarnings,
                                   String displayName,
                                   String shortDescription,
                                   String overview,
                                   String avatarAction,
                                   String avatarUploadId) {

    public PluginPublishRequest {
        confirmWarnings = confirmWarnings == null ? List.of() : List.copyOf(confirmWarnings);
    }
}
