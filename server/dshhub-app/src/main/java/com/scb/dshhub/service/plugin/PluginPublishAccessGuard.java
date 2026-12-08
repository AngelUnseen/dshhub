package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceMemberService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityRules;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.dto.PluginSubmitCapabilitiesResponse;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 「这个用户能不能往这个空间发布」的唯一判定入口。
 *
 * <p>preview 与 publish 都必须过这里，且必须过**同一份**判定：
 * 预检放行了、受理又拒绝，用户会先传完 50 MiB 再看到 403；反过来更糟——
 * 预检拒绝的路径如果受理放行，就等于绕过能力开关。
 *
 * <p>判定与前端「入口置灰」共用 {@link PluginSubmitCapabilityRules}（T04），
 * 这里只是把「空间解析 + 成员校验 + 能力拒绝」三步固定下来。
 */
public class PluginPublishAccessGuard {

    private final NamespaceRepository namespaces;
    private final NamespaceMemberService namespaceMembers;
    private final PluginSubmitCapabilityConfig capabilityConfig;

    public PluginPublishAccessGuard(NamespaceRepository namespaces,
                                    NamespaceMemberService namespaceMembers,
                                    PluginSubmitCapabilityConfig capabilityConfig) {
        this.namespaces = Objects.requireNonNull(namespaces);
        this.namespaceMembers = Objects.requireNonNull(namespaceMembers);
        this.capabilityConfig = Objects.requireNonNull(capabilityConfig);
    }

    /**
     * 解析目标空间并完成成员/能力校验，返回可用于写入命名空间 ID 的实体。
     *
     * @throws DomainBadRequestException  slug 缺失或空间生命周期不可写
     * @throws DomainForbiddenException   无成员身份，或能力开关关闭
     */
    public Namespace requireWritableNamespace(String namespaceSlug, String actorId,
                                              Map<Long, NamespaceRole> namespaceRoles) {
        if (actorId == null || actorId.isBlank()) {
            throw new DomainForbiddenException("plugin.error.noPermission");
        }
        Namespace namespace = requireNamespace(namespaceSlug);
        if (namespaceRoles == null || !namespaceRoles.containsKey(namespace.getId())) {
            throw new DomainForbiddenException("plugin.error.noPermission");
        }
        requireSubmitCapability(namespace);
        return namespace;
    }

    private Namespace requireNamespace(String namespaceSlug) {
        if (namespaceSlug == null || namespaceSlug.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        return namespaces.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainForbiddenException("plugin.error.noPermission"));
    }

    /**
     * 绕过 UI 直连时的拒绝：判定与「入口置灰」完全同源，不可用时不可能过。
     *
     * <p>错误码归属（<b>不新增码</b>）：全局止血 → {@code PLUGIN_AUTH_PUBLISH_DISABLED}；
     * 团队空间开关未开 → {@code PLUGIN_AUTH_REVIEW_NOT_READY}；空间冻结/归档 → 复用既有
     * 命名空间生命周期守卫（{@code error.namespace.frozen} / {@code error.namespace.archived}，400）。
     */
    private void requireSubmitCapability(Namespace namespace) {
        PluginSubmitCapabilityRules.Capability capability =
                evaluateCapability(namespace, needsReview(namespace));
        if (capability.available()) {
            return;
        }
        String reasonCode = capability.reasonCode();
        if (PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED.equals(reasonCode)) {
            throw new DomainForbiddenException("plugin.error.uploadSourceDisabled",
                    "PLUGIN_AUTH_PUBLISH_DISABLED", Map.of("reasonCode", reasonCode));
        }
        if (PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY.equals(reasonCode)) {
            throw new DomainForbiddenException("plugin.error.uploadSourceDisabled",
                    "PLUGIN_AUTH_REVIEW_NOT_READY", Map.of("reasonCode", reasonCode));
        }
        assertNamespaceWritable(namespace, reasonCode);
    }

    private boolean needsReview(Namespace namespace) {
        return PluginSubmitCapabilityRules.isTeam(namespace.getType())
                && !namespaceMembers.isSingleMemberTeam(namespace);
    }

    /**
     * 发布入口可用性投影（原 {@code /submit-capabilities}，现 {@code /publish-capabilities}）。
     *
     * <p>与 {@link #requireWritableNamespace} 同源：列表里显示「可用」的空间，提交时一定能过；
     * 显示「不可用」的，提交一定被同一段判定拒绝。两处共用 {@link PluginSubmitCapabilityRules}，
     * 不各写一份优先级。
     */
    public PluginSubmitCapabilitiesResponse resolveCapability(
            Map<Long, NamespaceRole> namespaceRoles) {
        List<Namespace> visible = new ArrayList<>();
        if (namespaceRoles != null && !namespaceRoles.isEmpty()) {
            visible.addAll(namespaces.findByIdIn(namespaceRoles.keySet().stream().toList()));
        }
        visible.removeIf(Objects::isNull);
        visible.sort(Comparator.comparing(Namespace::getSlug,
                Comparator.nullsLast(Comparator.naturalOrder())));

        List<PluginSubmitCapabilitiesResponse.NamespaceCapability> capabilities = new ArrayList<>();
        for (Namespace namespace : visible) {
            boolean needsReview = needsReview(namespace);
            capabilities.add(PluginSubmitCapabilitiesResponse.NamespaceCapability.of(
                    namespace.getSlug(),
                    needsReview ? PluginSubmitCapabilityRules.KIND_TEAM
                            : PluginSubmitCapabilityRules.KIND_PERSONAL,
                    evaluateCapability(namespace, needsReview)));
        }
        boolean available = capabilities.stream()
                .anyMatch(PluginSubmitCapabilitiesResponse.NamespaceCapability::available);
        return new PluginSubmitCapabilitiesResponse(available,
                available ? null : topLevelReason(capabilities), capabilities);
    }

    private PluginSubmitCapabilityRules.Capability evaluateCapability(Namespace namespace,
                                                                     boolean needsReview) {
        return PluginSubmitCapabilityRules.evaluate(namespace.getType(), namespace.getStatus(),
                capabilityConfig.globalPublishEnabled(),
                capabilityConfig.teamSpaceSubmitEnabled() || !needsReview);
    }

    /**
     * 顶层原因码：全局关优先，其次团队未开放，最后空间未开放。
     * 一个空间都没有时按「空间未开放」处理（fail-closed，绝不返回「可用」）。
     */
    private String topLevelReason(
            List<PluginSubmitCapabilitiesResponse.NamespaceCapability> capabilities) {
        if (!capabilityConfig.globalPublishEnabled()) {
            return PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED;
        }
        boolean teamNotReady = capabilities.stream()
                .anyMatch(capability -> PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY
                        .equals(capability.reasonCode()));
        if (teamNotReady) {
            return PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY;
        }
        return PluginSubmitCapabilityRules.REASON_SPACE_NOT_ENABLED;
    }

    /** 非 {@code ACTIVE} 的空间一律不可写入；未知状态按能力不足拒绝，绝不放行。 */
    private void assertNamespaceWritable(Namespace namespace, String reasonCode) {
        NamespaceStatus status = namespace.getStatus();
        if (status == NamespaceStatus.FROZEN) {
            throw new DomainBadRequestException("error.namespace.frozen", namespace.getSlug());
        }
        if (status == NamespaceStatus.ARCHIVED) {
            throw new DomainBadRequestException("error.namespace.archived", namespace.getSlug());
        }
        throw new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION",
                Map.of("reasonCode", reasonCode));
    }
}
