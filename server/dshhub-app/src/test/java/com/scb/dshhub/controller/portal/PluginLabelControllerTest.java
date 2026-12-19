package com.scb.dshhub.controller.portal;

import com.scb.dshhub.domain.audit.AuditAction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelDefinitionRepository;
import com.scb.dshhub.domain.label.LabelDefinitionService;
import com.scb.dshhub.domain.label.LabelPermissionChecker;
import com.scb.dshhub.domain.label.LabelTranslation;
import com.scb.dshhub.domain.label.LabelType;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.*;
import com.scb.dshhub.domain.plugin.service.PluginLabelService;
import com.scb.dshhub.domain.skill.SkillOwnerAccessPolicy;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.exception.GlobalExceptionHandler;
import com.scb.dshhub.metrics.DSHHubMetrics;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.security.SensitiveLogSanitizer;
import com.scb.dshhub.service.LabelDtoProjector;
import com.scb.dshhub.service.LabelLocalizationService;
import com.scb.dshhub.service.plugin.PluginIndexSyncService;
import com.scb.dshhub.service.plugin.PluginLabelAppService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpMethod;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PluginLabelControllerTest {
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @ParameterizedTest(name = "{0} {1} {2} returns {3}")
    @MethodSource("permissions")
    void labelMutationsAuthorizeAndRecordOnlySuccessfulChanges(
            Actor actor, LabelType type, HttpMethod method, int expectedStatus) throws Exception {
        var namespaces = mock(NamespaceRepository.class);
        var plugins = mock(PluginRepository.class);
        var links = mock(PluginLabelRepository.class);
        var definitions = mock(LabelDefinitionRepository.class);
        var index = mock(PluginIndexSyncService.class);
        var audit = mock(AuditLogService.class);
        var rbac = mock(RbacService.class);
        var requestId = mock(RequestIdAccessor.class);
        when(requestId.current()).thenReturn("trace-123");
        when(rbac.getUserRoleCodes(actor.id()))
                .thenReturn(actor.superAdmin() ? Set.of("SUPER_ADMIN") : Set.of());
        var namespace = new Namespace("team", "Team", "author");
        ReflectionTestUtils.setField(namespace, "id", 1L);
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        var plugin = new Plugin(1L, "demo", "dsh-demo", "author", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 2L);
        plugin.pointToLatestVersion(42L);
        // 写路径与技能侧同形：按 namespace+slug 解析（不加行锁），领域服务再按 id 取一次资源。
        when(plugins.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(Optional.of(plugin));
        when(plugins.findById(2L)).thenReturn(Optional.of(plugin));
        var definition = new LabelDefinition("pick", type, true, 1, "super");
        ReflectionTestUtils.setField(definition, "id", 3L);
        when(definitions.findBySlugIgnoreCase("pick")).thenReturn(Optional.of(definition));
        boolean attach = HttpMethod.PUT.equals(method);
        // attach 会把 save 的返回值投影成响应体，mock 默认返回 null 会让 List.of(...) 直接 NPE。
        when(links.findByPluginId(2L)).thenReturn(List.of());
        when(links.findByPluginIdAndLabelId(2L, 3L)).thenReturn(attach
                ? Optional.empty()
                : Optional.of(new PluginLabel(2L, 3L, "author")));
        when(links.save(any(PluginLabel.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var responseFactory = new ApiResponseFactory(new StaticMessageSource(), clock, requestId);
        // 写入口返回投影后的标签（与技能侧同形），投影所需的定义与翻译在这里给全。
        var labelDefinitions = mock(LabelDefinitionService.class);
        when(labelDefinitions.listByIds(any())).thenReturn(List.of(definition));
        when(labelDefinitions.listTranslationsByLabelIds(any())).thenReturn(Map.of());
        var app = new PluginLabelAppService(namespaces, plugins,
                new PluginLabelService(plugins, definitions, links,
                        new LabelPermissionChecker(mock(SkillOwnerAccessPolicy.class), mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class)), 10),
                new LabelDtoProjector(labelDefinitions, new LabelLocalizationService()),
                new PluginVisibilityChecker(), rbac, index, audit, requestId);
        var mvc = MockMvcBuilders.standaloneSetup(new PluginLabelController(app, responseFactory))
                .setControllerAdvice(new GlobalExceptionHandler(responseFactory,
                        mock(SensitiveLogSanitizer.class), mock(DSHHubMetrics.class), requestId))
                .build();

        var roles = actor.role() == null ? Map.<Long, NamespaceRole>of() : Map.of(1L, actor.role());

        var result = mvc.perform(request(method, "/api/v1/plugins/team/demo/labels/pick")
                .requestAttr("userId", actor.id())
                .requestAttr("userNsRoles", roles)
                .header("User-Agent", "S27"))
                .andExpect(status().is(expectedStatus));

        if (expectedStatus == 200) {
            result.andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.msg").value(attach
                            ? "response.success.updated" : "response.success.deleted"));
            if (attach) {
                result.andExpect(jsonPath("$.data.slug").value("pick"))
                        .andExpect(jsonPath("$.data.type").value(type.name()));
            } else {
                result.andExpect(jsonPath("$.data.message").value("Label detached"));
            }
            // 标签不是插件版本的一部分：挂摘只标脏索引，不动 updated_at（与技能侧一致）。
            assertThat(plugin.getUpdatedAt()).isNull();
            verify(index).rebuildPlugin();
            verify(audit).record(eq(actor.id()), eq(attach ? AuditAction.ATTACH_PLUGIN_LABEL : AuditAction.DETACH_PLUGIN_LABEL),
                    eq("PLUGIN"), eq(2L), eq("trace-123"), any(), eq("S27"), contains("pick"));
            if (attach) {
                verify(links).save(any(PluginLabel.class));
            } else {
                verify(links).delete(any(PluginLabel.class));
            }
        } else {
            assertThat(plugin.getUpdatedAt()).isNull();
            verifyNoInteractions(index, audit);
        }
    }

    @Test
    void listLabelsIsAnonymousReadableAndMatchesTheSkillOrder() throws Exception {
        var fixture = new ListFixture(PluginVisibility.PUBLIC);
        // 与技能侧同口径（type 名称 + slug）：PRIVILEGED 字典序在前，sort_order 不参与排序。
        fixture.labelsOf(2L,
                definition(3L, "second", LabelType.PRIVILEGED, 20),
                definition(4L, "first", LabelType.RECOMMENDED, 10));

        // 匿名：没有 userId / userNsRoles 请求属性。
        fixture.mvc.perform(get("/api/web/plugins/team/demo/labels"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.msg").value("response.success.read"))
                .andExpect(jsonPath("$.data[0].slug").value("second"))
                .andExpect(jsonPath("$.data[0].type").value("PRIVILEGED"))
                .andExpect(jsonPath("$.data[1].slug").value("first"));

        // 匿名不查 RBAC：用户 id 为空时不应产生任何角色查询。
        verifyNoInteractions(fixture.rbac);
    }

    @Test
    void listLabelsAlsoServesTheV1Prefix() throws Exception {
        var fixture = new ListFixture(PluginVisibility.PUBLIC);
        fixture.labelsOf(2L);

        fixture.mvc.perform(get("/api/v1/plugins/team/demo/labels"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    void listLabelsIsReadableByTheAuthorOfAnUnpublishedPlugin() throws Exception {
        // 草稿详情页（OWNER_PREVIEW）上的标签面板要能在同一套解析下读到数据。
        var fixture = new ListFixture(PluginVisibility.PUBLIC, false);
        when(fixture.rbac.getUserRoleCodes("author")).thenReturn(Set.of());
        fixture.labelsOf(2L, definition(3L, "pick", LabelType.RECOMMENDED, 1));

        fixture.mvc.perform(get("/api/web/plugins/team/demo/labels").requestAttr("userId", "author"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].slug").value("pick"));
    }

    @Test
    void listLabelsDeniesUnpublishedPluginsToNonAuthorsWith403() throws Exception {
        var fixture = new ListFixture(PluginVisibility.PUBLIC, false);
        when(fixture.rbac.getUserRoleCodes("stranger")).thenReturn(Set.of());

        // 未上架插件走 VisibilityChecker 的 latestVersionId 分支：仅作者可读，其余 403（与技能侧同形）。
        fixture.mvc.perform(get("/api/v1/plugins/team/demo/labels").requestAttr("userId", "stranger"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.msg").value("error.plugin.access.denied"));
        fixture.mvc.perform(get("/api/v1/plugins/team/demo/labels")
                        .requestAttr("userId", "admin")
                        .requestAttr("userNsRoles", Map.of(1L, NamespaceRole.ADMIN)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.msg").value("error.plugin.access.denied"));
        verifyNoInteractions(fixture.definitions);
    }

    @Test
    void listLabelsMapsInvisiblePluginsTo403() throws Exception {
        var fixture = new ListFixture(PluginVisibility.PRIVATE);

        fixture.mvc.perform(get("/api/v1/plugins/team/demo/labels"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.msg").value("error.plugin.access.denied"));
        verifyNoInteractions(fixture.definitions);
    }

    @Test
    void listLabelsUsesDistinctMessageKeysForMissingNamespaceAndPlugin() throws Exception {
        var fixture = new ListFixture(PluginVisibility.PUBLIC);
        when(fixture.namespaces.findBySlug("ghost")).thenReturn(Optional.empty());

        fixture.mvc.perform(get("/api/v1/plugins/ghost/demo/labels"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("error.namespace.slug.notFound"));

        // 空间存在、插件不存在（含"从未上架"）走另一条 message key。
        when(fixture.plugins.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(Optional.empty());
        fixture.mvc.perform(get("/api/v1/plugins/team/demo/labels"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("error.plugin.notFound"));
    }

    @Test
    void listLabelsDeniesUnpublishedPluginToAnonymousWith403() throws Exception {
        var fixture = new ListFixture(PluginVisibility.PUBLIC);
        // 有记录但没有已上架版本：VisibilityChecker 的 latestVersionId 分支拒绝匿名访问。
        fixture.plugin.clearLatestVersion();

        fixture.mvc.perform(get("/api/v1/plugins/team/demo/labels"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.msg").value("error.plugin.access.denied"));
    }

    static Stream<Arguments> permissions() {
        return Stream.of(new Actor("author", null, false, true),
                        new Actor("admin", NamespaceRole.ADMIN, false, true),
                        new Actor("super", null, true, true),
                        new Actor("member", NamespaceRole.MEMBER, false, false),
                        new Actor("outsider", null, false, false))
                .flatMap(actor -> Stream.of(LabelType.RECOMMENDED, LabelType.PRIVILEGED)
                        .flatMap(type -> Stream.of(HttpMethod.PUT, HttpMethod.DELETE)
                                .map(method -> Arguments.of(actor, type, method,
                                        actor.manager() && (actor.superAdmin() || type == LabelType.RECOMMENDED)
                                                ? 200 : 403))));
    }

    record Actor(String id, NamespaceRole role, boolean superAdmin, boolean manager) {
    }

    private static LabelDefinition definition(Long id, String slug, LabelType type, int sortOrder) {
        var definition = new LabelDefinition(slug, type, true, sortOrder, "operator");
        ReflectionTestUtils.setField(definition, "id", id);
        return definition;
    }

    /** 读取用例的共用装配：空间 / 插件解析与投影全在应用服务里，这里替换仓储与词表。 */
    private static final class ListFixture {
        private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
        private final PluginRepository plugins = mock(PluginRepository.class);
        private final PluginLabelRepository links = mock(PluginLabelRepository.class);
        private final LabelDefinitionService definitions = mock(LabelDefinitionService.class);
        private final RbacService rbac = mock(RbacService.class);
        private final Plugin plugin;
        private final MockMvc mvc;

        private ListFixture(PluginVisibility visibility) {
            this(visibility, true);
        }

        private ListFixture(PluginVisibility visibility, boolean listed) {
            var namespace = new Namespace("team", "Team", "author");
            ReflectionTestUtils.setField(namespace, "id", 1L);
            when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
            plugin = new Plugin(1L, "demo", "dsh-demo", "author", visibility);
            ReflectionTestUtils.setField(plugin, "id", 2L);
            if (listed) {
                plugin.pointToLatestVersion(42L);
            }
            when(plugins.findByNamespaceIdAndSlug(1L, "demo")).thenReturn(Optional.of(plugin));

            var requestId = mock(RequestIdAccessor.class);
            when(requestId.current()).thenReturn("trace-list");
            var responseFactory = new ApiResponseFactory(new StaticMessageSource(),
                    Clock.fixed(NOW, ZoneOffset.UTC), requestId);
            var app = new PluginLabelAppService(namespaces, plugins,
                    new PluginLabelService(plugins, mock(LabelDefinitionRepository.class), links,
                            new LabelPermissionChecker(mock(SkillOwnerAccessPolicy.class), mock(com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy.class)), 10),
                    new LabelDtoProjector(definitions, new LabelLocalizationService()),
                    new PluginVisibilityChecker(), rbac, mock(PluginIndexSyncService.class),
                    mock(AuditLogService.class), requestId);
            this.mvc = MockMvcBuilders.standaloneSetup(new PluginLabelController(app, responseFactory))
                    .setControllerAdvice(new GlobalExceptionHandler(responseFactory,
                            mock(SensitiveLogSanitizer.class), mock(DSHHubMetrics.class), requestId))
                    .build();
        }

        private void labelsOf(Long pluginId, LabelDefinition... catalog) {
            when(links.findByPluginId(pluginId)).thenReturn(
                    Stream.of(catalog).map(definition -> new PluginLabel(pluginId, (Long) idOf(definition), "author"))
                            .toList());
            when(definitions.listByIds(any())).thenReturn(List.of(catalog));
            when(definitions.listTranslationsByLabelIds(any())).thenReturn(Map.<Long, List<LabelTranslation>>of());
        }

        private static Object idOf(LabelDefinition definition) {
            return ReflectionTestUtils.getField(definition, "id");
        }
    }
}
