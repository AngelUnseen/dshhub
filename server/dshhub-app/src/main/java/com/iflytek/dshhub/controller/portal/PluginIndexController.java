package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.domain.plugin.PluginIconStorePort;
import com.iflytek.dshhub.domain.plugin.PluginMarketContract;
import com.iflytek.dshhub.service.plugin.PluginIndexReadCache;
import com.iflytek.dshhub.service.plugin.PluginIndexService;
import com.iflytek.dshhub.service.plugin.PluginInstallDocService;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code /dsh/**} 的只读公开端点（design §7.1、§4.4）。
 *
 * <p>四条硬约束逐条落到返回类型上：
 * <ol>
 *   <li><b>绝不返回 3xx</b>：全部方法返回 {@link ResponseEntity} 并显式给出状态码，
 *       没有一处 {@code sendRedirect} 或 {@code RedirectView}。DSH 客户端会把 30x 当成索引源异常；</li>
 *   <li><b>只允许 200 / 304 / 404 / 503</b>：{@code 503} 是市场开关关闭，{@code 404} 是指针尚未生成
 *       或文档/图标不存在；</li>
 *   <li><b>匿名可读</b>：不读会话、不读 Cookie（安全链里 {@code /dsh/**} 是 {@code permitAll}）；</li>
 *   <li><b>UTF-8 字节直出</b>：索引与文档都以 {@code byte[]} 返回，不经消息转换器二次编码。</li>
 * </ol>
 */
@RestController
public class PluginIndexController {

    private static final MediaType TEXT_MARKDOWN_UTF8 =
            new MediaType("text", "markdown", StandardCharsets.UTF_8);
    private static final MediaType APPLICATION_JSON_UTF8 =
            new MediaType("application", "json", StandardCharsets.UTF_8);

    private static final String ICON_KEY_PATTERN = "^[a-f0-9]{16}(\\.(svg|png|jpg|webp))?$";

    private final PluginIndexService indexService;
    private final PluginInstallDocService installDocService;
    private final PluginIconStorePort iconStore;

    public PluginIndexController(PluginIndexService indexService,
                                 PluginInstallDocService installDocService,
                                 PluginIconStorePort iconStore) {
        this.indexService = indexService;
        this.installDocService = installDocService;
        this.iconStore = iconStore;
    }

    /**
     * {@code GET /dsh/index.json}：format 1 索引；匿名、无重定向；ETag / 304。
     *
     * <p>状态码只有三种：200（有索引）、304（{@code If-None-Match} 命中）、503（市场关闭）、
     * 404（指针未生成，首次部署前）。
     */
    @GetMapping(PluginMarketContract.INDEX_DOC_PATH)
    public ResponseEntity<byte[]> index(
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        if (!indexService.marketEnabled()) {
            // 市场关闭：503（不是 302、不是 404——运维要能区分"关掉了"与"还没有索引"）。
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .build();
        }
        Optional<PluginIndexReadCache.Snapshot> snapshot = indexService.currentIndex();
        if (snapshot.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .build();
        }
        PluginIndexReadCache.Snapshot current = snapshot.get();
        if (matchesEtag(ifNoneMatch, current.etag())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .header(HttpHeaders.ETAG, current.etag())
                    .header(HttpHeaders.CACHE_CONTROL, PluginMarketContract.INDEX_CACHE_CONTROL)
                    .header("X-Content-Type-Options", "nosniff")
                    .build();
        }
        return ResponseEntity.ok()
                .contentType(APPLICATION_JSON_UTF8)
                .header(HttpHeaders.ETAG, current.etag())
                .header(HttpHeaders.CACHE_CONTROL, PluginMarketContract.INDEX_CACHE_CONTROL)
                .header("X-Content-Type-Options", "nosniff")
                .body(current.bytes());
    }

    /**
     * {@code GET /dsh/icons/{key}}：图标字节。
     *
     * <p>键先按冻结正则校验：非法键直接 404，<b>不</b>把用户输入拼进对象键（防路径穿越）。
     */
    @GetMapping(PluginMarketContract.ICON_KEY_PREFIX + "{key}")
    public ResponseEntity<byte[]> icon(@PathVariable String key) {
        if (key == null || !key.matches(ICON_KEY_PATTERN)) {
            return ResponseEntity.notFound().build();
        }
        String objectKey = PluginMarketContract.ICON_KEY_PREFIX + key;
        if (!installDocService.isPublicIcon(objectKey)) {
            return ResponseEntity.notFound().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
        }
        return iconStore.find(objectKey)
                .map(asset -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(asset.contentType()))
                        .header(HttpHeaders.CACHE_CONTROL, PluginMarketContract.ICON_CACHE_CONTROL)
                        .header("X-Content-Type-Options", "nosniff")
                        .body(asset.bytes()))
                // 无图标是正常情况（前端用首字母占位），404 而不是 500。
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** {@code GET /dsh/install/index.md}：全站安装索引（前 50 个插件）。 */
    @GetMapping(PluginMarketContract.INSTALL_DOC_PATH_PREFIX + "index.md")
    public ResponseEntity<byte[]> installIndexDoc() {
        String markdown = installDocService.renderIndexDoc();
        return markdownResponse(markdown);
    }

    /**
     * {@code GET /dsh/install/{ns}/{slug}/{version}.md}：精确版本的安装文档。
     *
     * <p>{@code YANKED} / 未上架 / 私有空间一律 404，<b>不得</b>重定向到最新版本——
     * 用户手上那份提示词写着 {@code 1.0.0}，重定向就等于让他装了一个没被承诺过的版本。
     */
    @GetMapping(PluginMarketContract.INSTALL_DOC_PATH_PREFIX + "{namespace}/{slug}/{version}.md")
    public ResponseEntity<byte[]> installDoc(@PathVariable String namespace,
                                             @PathVariable String slug,
                                             @PathVariable String version) {
        return installDocService.renderInstallDoc(namespace, slug, version)
                .map(this::markdownResponse)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * {@code GET /dsh/install/{ns}/{slug}.md}：旧路径别名，等价于"最新 {@code LISTED} 版本"。
     *
     * <p>直接 200 返回最新内容，<b>不做 302</b>（§7.1 明确要求）。
     */
    @GetMapping(PluginMarketContract.INSTALL_DOC_PATH_PREFIX + "{namespace}/{slug}.md")
    public ResponseEntity<byte[]> installDocLatest(@PathVariable String namespace,
                                                   @PathVariable String slug) {
        return installDocService.renderInstallDoc(namespace, slug, null)
                .map(this::markdownResponse)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private ResponseEntity<byte[]> markdownResponse(String markdown) {
        return ResponseEntity.ok()
                .contentType(TEXT_MARKDOWN_UTF8)
                .header(HttpHeaders.CACHE_CONTROL, PluginMarketContract.INSTALL_DOC_CACHE_CONTROL)
                .header("X-Content-Type-Options", "nosniff")
                .body(markdown.getBytes(StandardCharsets.UTF_8));
    }

    /** ETag 弱比较：{@code If-None-Match} 可能是逗号分隔列表，也可能带 {@code W/} 前缀。 */
    private static boolean matchesEtag(String ifNoneMatch, String etag) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank()) {
            return false;
        }
        for (String candidate : ifNoneMatch.split(",")) {
            String trimmed = candidate.trim();
            if (trimmed.startsWith("W/")) {
                trimmed = trimmed.substring(2);
            }
            if ("*".equals(trimmed) || etag.equals(trimmed)) {
                return true;
            }
        }
        return false;
    }
}
