package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.plugin.PluginPublicUrlBuilder;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PluginDetailResponse;
import com.iflytek.dshhub.dto.PluginMarketInfoResponse;
import com.iflytek.dshhub.dto.PluginPage;
import com.iflytek.dshhub.dto.PluginVersionSummaryResponse;
import com.iflytek.dshhub.repository.PluginPageQueryRepository;
import com.iflytek.dshhub.service.plugin.PluginIndexService;
import com.iflytek.dshhub.service.plugin.PluginQueryService;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 插件市场的公开读端点（design §7.1 匿名段）。
 *
 * <p>四条口径：
 * <ol>
 *   <li><b>匿名可读</b>：{@code /api/v1/plugins/market}、详情、版本列表都在安全链里
 *       {@code permitAll}（见 {@code RouteSecurityPolicyRegistry}）；</li>
 *   <li><b>403 与 404 不合并</b>：详情页"私有空间你看不了"是 403，"没有这个东西 / 未上架"是 404；
 *       {@code /dsh/*} 侧则统一 404（不泄漏存在性）；</li>
 *   <li><b>{@code installPrompt} 是唯一复制入口</b>：句中的两处版本由服务端同一变量拼两次，
 *       前端不得拼、不得替换；因此详情响应 {@code Cache-Control: no-store}；</li>
 *   <li><b>索引源地址由后端生成</b>：前端不拼 URL（子路径部署下前端拼接必然错位）。</li>
 * </ol>
 */
@RestController
@RequestMapping("/api/v1/plugins")
public class PluginController extends BaseApiController {

    private static final String NO_STORE = "no-store";

    private final PluginQueryService queryService;
    private final PluginIndexService indexService;
    private final PluginPageQueryRepository pageQueryRepository;
    private final PluginPublicUrlBuilder urls;
    private final ApiResponseFactory responseFactory;

    public PluginController(PluginQueryService queryService,
                            PluginIndexService indexService,
                            PluginPageQueryRepository pageQueryRepository,
                            PluginPublicUrlBuilder urls,
                            ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.queryService = queryService;
        this.indexService = indexService;
        this.pageQueryRepository = pageQueryRepository;
        this.urls = urls;
        this.responseFactory = responseFactory;
    }

    /**
     * 市场插件列表（匿名可读；{@code design §7.1}）。
     *
     * <p>四条口径：
     * <ol>
     *   <li>只列"公开空间 + {@code PUBLIC}"的插件：判定由
     *       {@link PluginPageQueryRepository} 走可见性策略，查询里不拼可见性条件；</li>
     *   <li>卡片可显示 {@code promptCopyCount}，<b>不</b>下发浏览数与任何裁决字段；</li>
     *   <li>{@code sort} 未知取值直接 400：静默降级成 {@code newest} 会让前端"排序点了没反应"
     *       却查不出原因；{@code page}/{@code size} 则截断（上限 48），因为越界分页没有语义歧义；</li>
     *   <li>{@code label} 使用与技能市场共用的标签词表。</li>
     * </ol>
     */
    @GetMapping
    public ResponseEntity<ApiResponse<PluginPage>> market(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) @Parameter(
                    schema = @Schema(ref = "#/components/schemas/PluginLabelSlug"))
            String label,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        PluginPageQueryRepository.MarketSort parsedSort = PluginPageQueryRepository.MarketSort
                .parse(sort)
                .orElseThrow(() -> new DomainBadRequestException("error.badRequest"));
        PluginPage result = pageQueryRepository.loadMarketPage(q, label, parsedSort,
                page == null ? 0 : page, size == null ? PluginPageQueryRepository.DEFAULT_MARKET_PAGE_SIZE : size);
        // 计数会随复制变化：缓存一分钟就会出现"卡片 128、详情 131"（三处同源的要求）。
        return withNoStore(ok("response.success.read", result));
    }

    /**
     * 市场页「索引源」段所需的运行时信息（{@code PRD §4} v2.19 ⑦）。
     *
     * <p>{@code indexUrl} / {@code installIndexDocUrl} 都由 {@link PluginPublicUrlBuilder} 生成，
     * 因此与 {@code /dsh/*} 实际路由同源，不会出现"页面上写一个地址、后端是另一个"。
     */
    @GetMapping("/market")
    public ApiResponse<PluginMarketInfoResponse> market() {
        PluginIndexService.IndexStateView state = indexService.state();
        PluginMarketInfoResponse response = new PluginMarketInfoResponse(
                urls.indexUrl(),
                urls.installIndexDocUrl(),
                indexService.marketEnabled(),
                indexService.uploadSourcesEnabled(),
                new PluginMarketInfoResponse.IndexState(state.dirty(), state.gen(),
                        state.lastBuiltAt(), state.pluginCount()));
        return ok("response.success.read", response);
    }

    /** 插件详情（匿名可读；范围外 403，未上架 404）。 */
    @GetMapping("/{namespace}/{slug}")
    public ResponseEntity<ApiResponse<PluginDetailResponse>> detail(
            @PathVariable String namespace,
            @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<PluginDetailResponse> lookup =
                queryService.detail(namespace, slug, PluginActorProjections.actor(principal, roles));
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (lookup.denial() == PluginQueryService.Denial.NOT_FOUND) {
            throw new DomainNotFoundException("error.notFound");
        }
        return withNoStore(ok("response.success.read", lookup.value()));
    }

    /** 版本列表（只读历史；与详情响应的 {@code versions[]} 同一份数据）。 */
    @GetMapping("/{namespace}/{slug}/versions")
    public ResponseEntity<ApiResponse<List<PluginVersionSummaryResponse>>> versions(
            @PathVariable String namespace,
            @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        PluginQueryService.Lookup<List<PluginVersionSummaryResponse>> lookup =
                queryService.versionList(namespace, slug, PluginActorProjections.actor(principal, roles));
        if (lookup.denial() == PluginQueryService.Denial.FORBIDDEN) {
            throw new DomainForbiddenException("error.forbidden");
        }
        if (lookup.denial() == PluginQueryService.Denial.NOT_FOUND) {
            throw new DomainNotFoundException("error.notFound");
        }
        return withNoStore(ok("response.success.read", lookup.value()));
    }

    /**
     * 详情与版本列表一律 {@code no-store}。
     *
     * <p>理由不是性能洁癖：{@code installPrompt} 可能已撤版，缓存一分钟就会让用户复制到一个
     * 已经 404 的安装文档，而他会以为是站点坏了（§7.2.1）。
     */
    private <T> ResponseEntity<ApiResponse<T>> withNoStore(ApiResponse<T> body) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, NO_STORE)
                .body(body);
    }
}
