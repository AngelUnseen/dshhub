package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginScanReportResponse;
import com.iflytek.dshhub.dto.PluginScanSummaryResponse;
import com.iflytek.dshhub.service.plugin.PluginQueryService;
import com.iflytek.dshhub.service.plugin.PluginScanSummaryService;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 扫描结论的两个读取面（design §7.1 匿名摘要、§7.2 治理侧完整报告）。
 *
 * <p>四条不能违反的口径：
 * <ol>
 *   <li><b>匿名面不下发任何披露</b>：{@code .../versions/{version}/security-scan} 只回
 *       {@code scanStatus}（v2.20 ② 全撤）。字段集由 DTO 逐键锁死，控制器不得"顺手加一个 verdict"；</li>
 *   <li><b>匿名面只声明 404</b>：不可见 / 未上架 / 版本不在可见历史 / 没有成功报告，全部 404，
 *       不区分原因（分开报错就成了探测信号）；</li>
 *   <li><b>治理面必须登录</b>：{@code /scan-reports/{id}} 在安全链里是 {@code authenticated}，
 *       且必须声明在插件的两段匿名通配（{@code namespace} + {@code slug}）之前——
 *       注册表首个命中生效，"顺序"就是这条端点的全部防线（T06 已踩过一次）；</li>
 *   <li><b>两处都 {@code no-store}</b>：重扫会改变结论，缓存一分钟就可能让审核人看着旧结论签字。</li>
 * </ol>
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginSecurityScanController extends BaseApiController {

    private static final String NO_STORE = "no-store";

    private final PluginScanSummaryService scanSummaryService;
    private final ApiResponseFactory responseFactory;

    public PluginSecurityScanController(PluginScanSummaryService scanSummaryService,
                                        ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.scanSummaryService = scanSummaryService;
        this.responseFactory = responseFactory;
    }

    /**
     * 某版本是否已有一次成功扫描（匿名可读，无任何披露）。
     *
     * <p>返回值刻意"贫瘠"到只有一个 {@code scanStatus}：用户侧本期不展示扫描结论，
     * 这个端点存在的意义是让详情页能判断"这一版是否已过闸门"，而不是展示结论。
     */
    @GetMapping("/{namespace}/{slug}/versions/{version}/security-scan")
    public ResponseEntity<ApiResponse<PluginScanSummaryResponse>> securityScan(
            @PathVariable String namespace,
            @PathVariable String slug,
            @PathVariable String version,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<PluginScanSummaryResponse> lookup = scanSummaryService.userSummary(
                namespace, slug, version, PluginActorProjections.actor(principal, roles));
        if (!lookup.isFound()) {
            // design 该端点只声明 200 / 404：不可见与"无成功报告"合并成 404，不泄漏存在性。
            throw new DomainNotFoundException("error.notFound");
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .body(ok("response.success.read", lookup.value()));
    }

    /**
     * 治理侧完整证据（登录可读；提交者 / 空间成员 / SKILL_ADMIN / SUPER_ADMIN）。
     *
     * <p>这是 v2.20 ② 之后唯一能读到 {@code 文件:行号} 证据与摘要的 HTTP 面。
     * 权限判定收敛在 {@code PluginScanReportAccessPolicy}，控制器只做身份提取与状态码映射。
     */
    @GetMapping("/scan-reports/{id}")
    public ResponseEntity<ApiResponse<PluginScanReportResponse>> scanReport(
            @PathVariable Long id,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<PluginScanReportResponse> lookup = scanSummaryService.governanceReport(
                id, principal == null ? null : principal.userId(),
                PluginActorProjections.memberNamespaceIds(roles),
                PluginActorProjections.platformRoles(principal));
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (lookup.denial() == PluginQueryService.Denial.NOT_FOUND) {
            throw new DomainNotFoundException("error.notFound");
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .body(ok("response.success.read", lookup.value()));
    }
}
