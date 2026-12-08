package com.scb.dshhub.service.plugin;

import java.util.List;

/**
 * 受理命令：{@code POST /plugins/{ns}/publish} 的请求体翻译。
 *
 * <p>只有四个字段，且<b>没有任何包坐标</b>：包名、版本、sha512、来源全部来自预检行。
 * 客户端即便夹带 {@code packageName} / {@code version}，也进不到这里——
 * 这是「受理只读预检冻结值」在类型上的保证，而不是运行期的一次字段校验。
 *
 * @param fileId           预检返回的裸对象键，原样回传
 * @param visibility       可见范围；缺失或非法一律 400，绝不兜底成 PUBLIC
 * @param confirmedWarnings 用户确认过的预检提示码
 */
public record PluginPublishCommand(String namespaceSlug,
                                   String fileId,
                                   String visibility,
                                   List<String> confirmedWarnings) {

    public PluginPublishCommand {
        confirmedWarnings = confirmedWarnings == null ? List.of() : List.copyOf(confirmedWarnings);
    }
}
