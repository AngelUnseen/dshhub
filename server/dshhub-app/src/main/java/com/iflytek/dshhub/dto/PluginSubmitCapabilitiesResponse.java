package com.iflytek.dshhub.dto;

import com.iflytek.dshhub.domain.plugin.PluginSubmitCapabilityRules;
import java.util.List;

/**
 * {@code GET /api/v1/plugins/submit-capabilities} 的响应体（design §7.2）。
 *
 * <p>提交入口可用性的<b>唯一判定来源</b>：三处入口与提交页的空间选择器都读这一个接口，
 * 前端不得按分期常量硬编码（design §10.1）。{@code reasonCode} 由服务端下发，
 * 前端按 {@code plugin.submit.capability.disabled.{reasonCode}} 取文案。
 *
 * <p>可用时 {@code reasonCode} 为 {@code null}；不可用时必有值。前端不认识的值
 * 降级为通用文案、不抛错（新码上线时旧前端不能崩）。
 */
public record PluginSubmitCapabilitiesResponse(
        boolean available,
        String reasonCode,
        List<NamespaceCapability> namespaces) {

    public PluginSubmitCapabilitiesResponse {
        namespaces = namespaces == null ? List.of() : List.copyOf(namespaces);
    }

    /**
     * 单个空间的可用性。
     *
     * @param namespace  空间 slug
     * @param kind       {@code PERSONAL} / {@code TEAM}（与 design §7.2 契约一致）
     * @param available  该空间此刻是否开放提交
     * @param reasonCode 不可用原因码；可用时为 {@code null}
     */
    public record NamespaceCapability(String namespace, String kind, boolean available,
                                      String reasonCode) {

        /** 从判定结果与空间元数据构造。 */
        public static NamespaceCapability of(String namespace, String kind,
                                             PluginSubmitCapabilityRules.Capability capability) {
            return new NamespaceCapability(namespace, kind, capability.available(),
                    capability.reasonCode());
        }
    }
}
