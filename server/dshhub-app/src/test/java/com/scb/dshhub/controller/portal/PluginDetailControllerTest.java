package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.domain.namespace.NamespaceMember;
import com.scb.dshhub.domain.namespace.NamespaceMemberRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.dto.PluginScanReportResponse;
import com.scb.dshhub.dto.PluginScanSummaryResponse;
import com.scb.dshhub.service.plugin.PluginLabelAppService;
import com.scb.dshhub.service.plugin.PluginQueryService;
import com.scb.dshhub.service.plugin.PluginScanSummaryService;
import com.scb.dshhub.service.plugin.PluginSearchAppService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "dshhub.public.base-url=https://dshhub.example.com")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PluginDetailControllerTest {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @MockBean private PluginQueryService query;
    @MockBean private PluginLabelAppService labels;
    @MockBean private PluginSearchAppService pluginSearch;
    @MockBean private PluginScanSummaryService scanSummaryService;
    @MockBean private NamespaceMemberRepository namespaceMembers;

    @Test
    void ignoresVersionQueryAndReturnsTheLatestVersionWithNoStore() throws Exception {
        // 详情投影承载领域版本投影，控制器再转成 PluginLifecycleVersionResponse（与技能侧同一分工）。
        var published = new PluginLifecycleProjectionService.VersionProjection(21L, "2.0.0", "PUBLISHED");
        var detail = new PluginQueryService.PluginDetailDTO(
                10L, "demo", "demo", "owner-1", "Owner", null,
                "PUBLIC", PluginStatus.ACTIVE.name(), 0L, false, 1L, false,
                published, published, null, null, "PUBLISHED",
                null, false, "demo", null, null, null, null);
        when(query.getPluginDetail(eq("team"), eq("demo"), any(), any(), any())).thenReturn(detail);
        when(labels.listPluginLabelsByPluginId(10L)).thenReturn(List.of());
        String path = "/api/v1/plugins/team/demo";
        byte[] body = mvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))))
                .andReturn().getResponse().getContentAsByteArray();
        byte[] bodyWithIgnoredVersion = mvc.perform(get(path).queryParam("version", "1.0.0"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))))
                // 安装提示词由前端组装：响应里没有 installPrompt，只有两项输入。
                .andExpect(jsonPath("$.data.installPrompt").doesNotExist())
                .andExpect(jsonPath("$.data.packageName").value("demo"))
                // 版本三件套与技能侧同名同义：页面只读 headlineVersion 决定展示哪一版。
                .andExpect(jsonPath("$.data.headlineVersion.version").value("2.0.0"))
                .andExpect(jsonPath("$.data.publishedVersion.version").value("2.0.0"))
                .andExpect(jsonPath("$.data.ownerPreviewVersion").doesNotExist())
                // 详情页 URL 由控制器拼（与技能侧同一分工），不是查询服务产出的字段。
                .andExpect(jsonPath("$.data.webUrl").value("https://dshhub.example.com/plugins/team/demo"))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(mapper.readTree(bodyWithIgnoredVersion).path("data"))
                .isEqualTo(mapper.readTree(body).path("data"));
        // 标签由控制器按投影里的 id 调标签应用服务填入。
        verify(labels, atLeastOnce()).listPluginLabelsByPluginId(10L);
    }

    @Test
    void versionFileEndpointServesTheReadmeAndReturnsNoContentWhenTheVersionHasNone() throws Exception {
        // 与技能侧 GET /versions/{v}/file?path=README.md 同一形状：同一段路径、同一个 path 参数、
        // 纯文本 + no-store，正文不进详情包。
        when(query.readPluginFile(eq("team"), eq("demo"), eq("1.1.0"), eq("README.md"), any(), any(), any()))
                .thenReturn(Optional.of("# Demo\n\n用法"));
        mvc.perform(get("/api/web/plugins/team/demo/versions/1.1.0/file").param("path", "README.md"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(content().contentTypeCompatibleWith("text/plain"))
                .andExpect(content().string("# Demo\n\n用法"));

        // 这个版本没有 README 是正常结果：204 而不是 404，前端按空态渲染。
        when(query.readPluginFile(eq("team"), eq("demo"), eq("1.0.0"), eq("README.md"), any(), any(), any()))
                .thenReturn(Optional.empty());
        mvc.perform(get("/api/web/plugins/team/demo/versions/1.0.0/file").param("path", "README.md"))
                .andExpect(status().isNoContent());
    }

    @Test
    void marketAndVersionListsUseTheGlobalNoStoreHeader() throws Exception {
        when(pluginSearch.search(any(), any(), any(), eq(0), eq(20), any(), any(), any()))
                .thenReturn(new PluginSearchAppService.SearchResponse(List.of(), 0, 0, 20));
        when(query.listVersions(eq("team"), eq("demo"), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        for (String path : List.of("/api/v1/plugins", "/api/v1/plugins/team/demo/versions")) {
            mvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))));
        }
        // 版本列表与技能侧同形：分页信封（items/total/page/size），不再是裸数组。
        mvc.perform(get("/api/v1/plugins/team/demo/versions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.total").value(0))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(20));
    }

    @Test
    void marketUsesRequestAttributesForTheCallerContext() throws Exception {
        when(pluginSearch.search(any(), any(), any(), eq(0), eq(20), any(), any(), any()))
                .thenReturn(new PluginSearchAppService.SearchResponse(List.of(), 0, 0, 20));
        var principal = new PlatformPrincipal("member-1", "Member", "member@example.com", null, "session", Set.of("USER"));
        var auth = new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        when(namespaceMembers.findByUserId("member-1")).thenReturn(List.of(
                new NamespaceMember(10L, "member-1", NamespaceRole.MEMBER),
                new NamespaceMember(20L, "member-1", NamespaceRole.ADMIN)));

        mvc.perform(get("/api/web/plugins")
                        .with(authentication(auth))
                        .param("userId", "client-supplied"))
                .andExpect(status().isOk());

        verify(pluginSearch).search(null, null, null, 0, 20, null, "member-1",
                Map.of(10L, NamespaceRole.MEMBER, 20L, NamespaceRole.ADMIN));

        var admin = new PlatformPrincipal("member-1", "Member", "member@example.com", null, "session", Set.of("SUPER_ADMIN"));
        var adminAuth = new UsernamePasswordAuthenticationToken(admin, null,
                List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));
        mvc.perform(get("/api/web/plugins").with(authentication(adminAuth))
                        .param("namespace", "team").param("include", "labels"))
                .andExpect(status().isOk());
        verify(pluginSearch).search(null, "team", null, 0, 20, null, "member-1",
                Map.of(10L, NamespaceRole.MEMBER, 20L, NamespaceRole.ADMIN));

        mvc.perform(get("/api/web/plugins").with(authentication(adminAuth))
                        .param("namespace", "team").param("include", "management"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void scanSummaryAndReportUseTheGlobalNoStoreHeader() throws Exception {
        when(scanSummaryService.userSummary(eq("team"), eq("demo"), eq("2.0.0"), any(), any(), any()))
                .thenReturn(PluginScanSummaryResponse.succeeded());
        var evidence = new PluginScanReportResponse(9L, 77L, 1, "SUCCESS", "review",
                mapper.createArrayNode(), mapper.createArrayNode(), mapper.createObjectNode(), mapper.createObjectNode(),
                false, "dsh-trust-check", 2, "fingerprint", "sha512", 1200, null, Instant.EPOCH);
        when(scanSummaryService.governanceReport(eq(9L), eq("reviewer"), any(), any()))
                .thenReturn(evidence);
        var principal = new PlatformPrincipal("reviewer", "Reviewer", "reviewer@example.com",
                null, "session", Set.of("SUPER_ADMIN"));
        var auth = new UsernamePasswordAuthenticationToken(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));

        mvc.perform(get("/api/v1/plugins/team/demo/versions/2.0.0/security-scan"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))))
                .andExpect(jsonPath("$.data.scanStatus").value(PluginScanSummaryResponse.SUCCEEDED));
        mvc.perform(get("/api/v1/plugins/scan-reports/9")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/plugins/scan-reports/9").with(authentication(auth)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", allOf(containsString("no-store"), containsString("must-revalidate"))))
                .andExpect(jsonPath("$.data.verdict").value("review"));
    }
}
