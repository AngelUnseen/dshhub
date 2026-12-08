package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityRules;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.PluginSubmitCapabilitiesResponse;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * T04：提交能力开关的「同一判定」双表面断言。
 *
 * <p>同一份规则必须同时决定两件事，任何一侧漂移都是缺陷：
 * <ul>
 *   <li>{@code GET /submit-capabilities}（入口置灰）——{@link PluginSubmitService#resolveCapability}；</li>
 *   <li>{@code POST /submissions}（绕过 UI 直连）——{@code accept()} 的第一段校验。</li>
 * </ul>
 * 因此这里对每个场景成对断言：能力接口说不可用 ⟺ 接口必须 403 且 {@code details.reasonCode} 一致；
 * 能力接口说可用 ⟺ 接口不得因能力原因 403（继续走到可见范围校验，证明闸门已放行）。
 */
class PluginSubmitServiceCapabilityTest {

    private static final long NAMESPACE_ID = 42L;
    private static final String SLUG = "team-alpha";

    @Test
    @DisplayName("global off: capability says publishDisabled and POST is 403 with the same reasonCode")
    void globalOffBlocksBothSurfaces() {
        PluginSubmitService service = serviceWith(new PluginSubmitCapabilityConfig(false, true),
                NamespaceType.GLOBAL, NamespaceStatus.ACTIVE);

        PluginSubmitCapabilitiesResponse capability = service.resolveCapability(Map.of(NAMESPACE_ID,
                NamespaceRole.OWNER));
        assertThat(capability.available()).isFalse();
        assertThat(capability.reasonCode()).isEqualTo(PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);
        assertThat(capability.namespaces()).hasSize(1);
        assertThat(capability.namespaces().get(0).reasonCode())
                .isEqualTo(PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED);

        LocalizedDomainException error = acceptAndCatch(service);
        assertThat(error.errorCode()).isEqualTo("PLUGIN_AUTH_PUBLISH_DISABLED");
        assertThat(error.statusCode()).isEqualTo(403);
        assertThat(error.details()).containsEntry("reasonCode", "publishDisabled")
                .doesNotContainKey("guidance");
    }

    @Test
    @DisplayName("team space before P1: capability says reviewNotReady and POST is 403 with the same reasonCode")
    void teamNotReadyBlocksBothSurfaces() {
        PluginSubmitService service = serviceWith(new PluginSubmitCapabilityConfig(true, false),
                NamespaceType.TEAM, NamespaceStatus.ACTIVE);

        PluginSubmitCapabilitiesResponse capability = service.resolveCapability(Map.of(NAMESPACE_ID,
                NamespaceRole.OWNER));
        assertThat(capability.available()).isFalse();
        assertThat(capability.reasonCode()).isEqualTo(PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY);

        LocalizedDomainException error = acceptAndCatch(service);
        assertThat(error.errorCode()).isEqualTo("PLUGIN_AUTH_REVIEW_NOT_READY");
        assertThat(error.statusCode()).isEqualTo(403);
        assertThat(error.details()).containsEntry("reasonCode", "reviewNotReady");
    }

    @Test
    @DisplayName("frozen namespace: spaceNotEnabled on the capability surface, 400 namespace guard on POST")
    void frozenNamespaceBlocksBothSurfaces() {
        PluginSubmitService service = serviceWith(new PluginSubmitCapabilityConfig(true, true),
                NamespaceType.GLOBAL, NamespaceStatus.FROZEN);

        PluginSubmitCapabilitiesResponse capability = service.resolveCapability(Map.of(NAMESPACE_ID,
                NamespaceRole.OWNER));
        assertThat(capability.available()).isFalse();
        assertThat(capability.reasonCode()).isEqualTo(PluginSubmitCapabilityRules.REASON_SPACE_NOT_ENABLED);

        // 直连拒绝复用既有命名空间生命周期守卫（与 SkillPublishService#assertNamespaceWritable 同一套
        // 消息码）：冻结空间是「400 + 命名空间语义」，不为它在插件码表里另造一个码。
        DomainBadRequestException error = catchThrowableOfType(() -> service.accept(
                PluginSubmitCommand.json(SLUG, null, "npm", Map.of("packageName", "demo")),
                "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER), null), DomainBadRequestException.class);

        assertThat(error).as("accept() must be stopped by the namespace lifecycle guard").isNotNull();
        assertThat(error.messageCode()).isEqualTo("error.namespace.frozen");
        assertThat(error.messageArgs()).containsExactly(SLUG);
        assertThat(error.statusCode()).isEqualTo(400);
        // 绝不能被当成「可以提交」放过；插件与技能现在共用同一异常家族，
        // 因此不再断言「不是 LocalizedDomainException」——那正是本次收敛要消除的差异。
    }

    @Test
    @DisplayName("archived namespace: same lifecycle guard, archived message code")
    void archivedNamespaceUsesTheLifecycleGuard() {
        PluginSubmitService service = serviceWith(new PluginSubmitCapabilityConfig(true, true),
                NamespaceType.TEAM, NamespaceStatus.ARCHIVED);

        assertThat(service.resolveCapability(Map.of(NAMESPACE_ID, NamespaceRole.OWNER)).reasonCode())
                .isEqualTo(PluginSubmitCapabilityRules.REASON_SPACE_NOT_ENABLED);

        DomainBadRequestException error = catchThrowableOfType(() -> service.accept(
                PluginSubmitCommand.json(SLUG, null, "npm", Map.of("packageName", "demo")),
                "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER), null), DomainBadRequestException.class);

        assertThat(error).isNotNull();
        assertThat(error.messageCode()).isEqualTo("error.namespace.archived");
        assertThat(error.messageArgs()).containsExactly(SLUG);
    }

    @Test
    @DisplayName("enabled space: the gate must let the request through to the visibility check")
    void enabledSpaceDoesNotReturn403() {
        PluginSubmitService service = serviceWith(new PluginSubmitCapabilityConfig(true, true),
                NamespaceType.TEAM, NamespaceStatus.ACTIVE);

        PluginSubmitCapabilitiesResponse capability = service.resolveCapability(Map.of(NAMESPACE_ID,
                NamespaceRole.OWNER));
        assertThat(capability.available()).isTrue();
        assertThat(capability.reasonCode()).isNull();

        // visibility 传空：若能力闸门误拦会得到 403，这里必须是 400 可见范围错误。
        LocalizedDomainException error = acceptAndCatch(service);
        assertThat(error.errorCode()).isEqualTo("PLUGIN_VALIDATION_VISIBILITY_INVALID");
        assertThat(error.statusCode()).isEqualTo(400);
    }

    @Test
    @DisplayName("mixed spaces: one usable personal space makes the top level available")
    void mixedSpacesUsePerSpaceVerdicts() {
        Namespace personal = namespace(NamespaceType.GLOBAL, NamespaceStatus.ACTIVE, "me");
        Namespace team = namespace(NamespaceType.TEAM, NamespaceStatus.ACTIVE, SLUG);
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        when(namespaces.findByIdIn(Mockito.anyList())).thenReturn(List.of(team, personal));
        when(namespaces.findBySlug(anyString())).thenReturn(Optional.empty());

        PluginSubmitService service = service(new PluginSubmitCapabilityConfig(true, false), namespaces);

        PluginSubmitCapabilitiesResponse capability = service.resolveCapability(Map.of(1L, NamespaceRole.OWNER,
                2L, NamespaceRole.MEMBER));
        assertThat(capability.available()).isTrue();
        assertThat(capability.reasonCode()).isNull();
        assertThat(capability.namespaces()).extracting(
                        PluginSubmitCapabilitiesResponse.NamespaceCapability::namespace)
                .containsExactly("me", SLUG);
        assertThat(capability.namespaces()).extracting(
                        PluginSubmitCapabilitiesResponse.NamespaceCapability::kind)
                .containsExactly(PluginSubmitCapabilityRules.KIND_PERSONAL,
                        PluginSubmitCapabilityRules.KIND_TEAM);
        assertThat(capability.namespaces()).extracting(
                        PluginSubmitCapabilitiesResponse.NamespaceCapability::available)
                .containsExactly(true, false);
        assertThat(capability.namespaces()).extracting(
                        PluginSubmitCapabilitiesResponse.NamespaceCapability::reasonCode)
                .containsExactly(null, PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY);
    }

    @Test
    @DisplayName("no space at all is fail-closed: unavailable with spaceNotEnabled")
    void noNamespaceIsFailClosed() {
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        PluginSubmitService service = service(new PluginSubmitCapabilityConfig(true, true), namespaces);

        PluginSubmitCapabilitiesResponse capability = service.resolveCapability(Map.of());
        assertThat(capability.available()).isFalse();
        assertThat(capability.reasonCode()).isEqualTo(PluginSubmitCapabilityRules.REASON_SPACE_NOT_ENABLED);
        assertThat(capability.namespaces()).isEmpty();

        assertThat(service.resolveCapability(null).available()).isFalse();
    }

    @Test
    @DisplayName("top level reason keeps the global switch ahead of the team flag")
    void topLevelReasonPriority() {
        Namespace team = namespace(NamespaceType.TEAM, NamespaceStatus.ACTIVE, SLUG);
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        when(namespaces.findByIdIn(Mockito.anyList())).thenReturn(List.of(team));
        PluginSubmitService service = service(new PluginSubmitCapabilityConfig(false, false), namespaces);

        PluginSubmitCapabilitiesResponse capability = service.resolveCapability(Map.of(NAMESPACE_ID,
                NamespaceRole.OWNER));
        assertThat(capability.reasonCode())
                .isEqualTo(PluginSubmitCapabilityRules.REASON_PUBLISH_DISABLED)
                .isNotEqualTo(PluginSubmitCapabilityRules.REASON_REVIEW_NOT_READY);
    }

    private LocalizedDomainException acceptAndCatch(PluginSubmitService service) {
        LocalizedDomainException error = catchThrowableOfType(() -> service.accept(
                PluginSubmitCommand.json(SLUG, null, "npm", Map.of("packageName", "demo")),
                "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER), null), LocalizedDomainException.class);
        assertThat(error).as("accept() must fail with a LocalizedDomainException").isNotNull();
        return error;
    }

    private PluginSubmitService serviceWith(PluginSubmitCapabilityConfig config,
                                                NamespaceType type,
                                                NamespaceStatus status) {
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        Namespace namespace = namespace(type, status, SLUG);
        when(namespaces.findBySlug(SLUG)).thenReturn(Optional.of(namespace));
        when(namespaces.findByIdIn(Mockito.anyList())).thenReturn(List.of(namespace));
        return service(config, namespaces);
    }

    @Test
    void oneMemberTeamUsesThePersonalSubmissionRule() {
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        Namespace team = namespace(NamespaceType.TEAM, NamespaceStatus.ACTIVE, SLUG);
        when(namespaces.findByIdIn(Mockito.anyList())).thenReturn(List.of(team));
        when(namespaces.findBySlug(SLUG)).thenReturn(Optional.of(team));
        var members = mock(com.scb.dshhub.domain.namespace.NamespaceMemberService.class);
        when(members.isSingleMemberTeam(team)).thenReturn(true);
        PluginSubmitService service = service(new PluginSubmitCapabilityConfig(true, false), namespaces, members);

        var capability = service.resolveCapability(Map.of(NAMESPACE_ID, NamespaceRole.OWNER));
        assertThat(capability.available()).isTrue();
        assertThat(capability.namespaces().getFirst().kind()).isEqualTo(PluginSubmitCapabilityRules.KIND_PERSONAL);
    }

    private PluginSubmitService service(PluginSubmitCapabilityConfig config,
                                            NamespaceRepository namespaces) {
        return service(config, namespaces, mock(com.scb.dshhub.domain.namespace.NamespaceMemberService.class));
    }

    private PluginSubmitService service(PluginSubmitCapabilityConfig config, NamespaceRepository namespaces,
                                        com.scb.dshhub.domain.namespace.NamespaceMemberService members) {
        ArchiveLimits limits = new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L);
        return new PluginSubmitService(
                mock(PluginRepository.class),
                mock(PluginVersionRepository.class),
                namespaces,
                members,
                mock(NpmRegistryPort.class),
                new SafeZipExtractor(),
                new NpmTarballNormalizer(),
                new PluginMetadataParser(),
                mock(ObjectStorageService.class),
                mock(AuditLogService.class),
                mock(RequestIdAccessor.class),
                limits,
                config,
                GitSourceConfig.disabled(),
                mock(PluginGitPreflight.class),
                mock(PluginNpmPreflight.class),
                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC));
    }

    private Namespace namespace(NamespaceType type, NamespaceStatus status, String slug) {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespace.getSlug()).thenReturn(slug);
        when(namespace.getType()).thenReturn(type);
        when(namespace.getStatus()).thenReturn(status);
        return namespace;
    }
}
