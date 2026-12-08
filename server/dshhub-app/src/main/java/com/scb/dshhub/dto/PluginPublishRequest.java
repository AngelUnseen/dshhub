package com.scb.dshhub.dto;

import java.util.List;

/**
 * {@code POST /api/v1|/api/web/plugins/{ns}/publish} 的请求体（决策定稿 §二）。
 *
 * <p>严格只有三项，且没有任何包坐标字段：包名、版本、来源、sha512 全部来自预检行。
 * 多带的字段不会被读取，因此「用请求里的版本盖掉仓库里的版本」这类问题在类型层面就不存在。
 *
 * @param fileId          预检返回的 fileId，原样回传
 * @param visibility      {@code PUBLIC} / {@code NAMESPACE_ONLY} / {@code PRIVATE}
 * @param confirmWarnings 用户确认过的预检提示码；漏确认会被 400 拒绝
 */
public record PluginPublishRequest(String fileId,
                                   String visibility,
                                   List<String> confirmWarnings) {

    public PluginPublishRequest {
        confirmWarnings = confirmWarnings == null ? List.of() : List.copyOf(confirmWarnings);
    }
}
