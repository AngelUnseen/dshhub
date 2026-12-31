package com.scb.dshhub.controller.portal;

import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.service.plugin.PluginIndexReadCache;
import com.scb.dshhub.service.plugin.PluginIndexService;
import com.scb.dshhub.service.plugin.PluginInstallDocService;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 公开插件索引与安装文档控制器。
 */
@RestController
public class PluginIndexController extends BaseApiController {

    private static final MediaType TEXT_MARKDOWN_UTF8 =
            new MediaType("text", "markdown", StandardCharsets.UTF_8);
    private static final MediaType APPLICATION_JSON_UTF8 =
            new MediaType("application", "json", StandardCharsets.UTF_8);

    private static final String ICON_KEY_PATTERN = "^[a-f0-9]{16}(\\.(svg|png|jpg|webp))?$";

    private final PluginIndexService pluginIndexService;
    private final PluginInstallDocService pluginInstallDocService;
    private final ObjectStorageService objectStorage;

    public PluginIndexController(PluginIndexService pluginIndexService,
                                 PluginInstallDocService pluginInstallDocService,
                                 ObjectStorageService objectStorage,
                                 ApiResponseFactory apiResponseFactory) {
        super(apiResponseFactory);
        this.pluginIndexService = pluginIndexService;
        this.pluginInstallDocService = pluginInstallDocService;
        this.objectStorage = objectStorage;
    }

    /**
     * 获取插件索引。
     */
    @GetMapping(PluginMarketContract.INDEX_DOC_PATH)
    public ResponseEntity<byte[]> index(
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        Optional<PluginIndexReadCache.Snapshot> snapshot = pluginIndexService.currentIndex();
        if (snapshot.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .build();
        }
        PluginIndexReadCache.Snapshot current = snapshot.get();
        if (matchesEtag(ifNoneMatch, current.etag())) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                    .header(HttpHeaders.ETAG, current.etag())
                    .header(HttpHeaders.CACHE_CONTROL, pluginIndexService.indexCacheControl())
                    .header("X-Content-Type-Options", "nosniff")
                    .build();
        }
        return ResponseEntity.ok()
                .contentType(APPLICATION_JSON_UTF8)
                .header(HttpHeaders.ETAG, current.etag())
                .header(HttpHeaders.CACHE_CONTROL, pluginIndexService.indexCacheControl())
                .header("X-Content-Type-Options", "nosniff")
                .body(current.bytes());
    }

    /**
     * 获取插件公开头像：`/plugin-avatars/{pluginId}/{uuid}.{ext}`，与对象键同构。
     */
    @GetMapping(PluginMarketContract.AVATAR_PATH_PREFIX + "{pluginId}/{file}")
    public ResponseEntity<byte[]> avatar(@PathVariable String pluginId, @PathVariable String file) {
        if (pluginId == null || !pluginId.matches("^[1-9][0-9]*$")) {
            return ResponseEntity.notFound().build();
        }
        String objectKey;
        try {
            objectKey = PluginMarketContract.avatarObjectKeyFromPath(Long.valueOf(pluginId), file);
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.notFound().build();
        }
        return servePublicIcon(objectKey);
    }

    /**
     * 存量 `dsh/icons/{key}` 兼容读：不迁移桶内旧对象，头像被替换后自然失效。
     */
    @GetMapping(PluginMarketContract.LEGACY_ICON_KEY_PREFIX + "{key}")
    public ResponseEntity<byte[]> icon(@PathVariable String key) {
        if (key == null || !key.matches(ICON_KEY_PATTERN)) {
            return ResponseEntity.notFound().build();
        }
        return servePublicIcon(PluginMarketContract.LEGACY_ICON_KEY_PREFIX + key);
    }

    private ResponseEntity<byte[]> servePublicIcon(String objectKey) {
        if (!pluginInstallDocService.isPublicIcon(objectKey)) {
            return ResponseEntity.notFound().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
        }
        if (!objectStorage.exists(objectKey)) {
            return ResponseEntity.notFound().build();
        }
        byte[] bytes;
        try (InputStream stream = objectStorage.getObject(objectKey)) {
            bytes = stream.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read the plugin icon", e);
        }
        String contentType = objectStorage.getMetadata(objectKey).contentType();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .header(HttpHeaders.CACHE_CONTROL, PluginMarketContract.ICON_CACHE_CONTROL)
                .header("X-Content-Type-Options", "nosniff")
                .body(bytes);
    }

    /**
     * 获取插件安装索引文档。
     */
    @GetMapping(PluginMarketContract.INSTALL_DOC_PATH_PREFIX + "index.md")
    public ResponseEntity<byte[]> installIndexDoc() {
        String markdown = pluginInstallDocService.renderIndexDoc();
        return markdownResponse(markdown);
    }

    /**
     * 获取指定版本的安装文档。
     */
    @GetMapping(PluginMarketContract.INSTALL_DOC_PATH_PREFIX + "{namespace}/{slug}/{version}.md")
    public ResponseEntity<byte[]> installDoc(@PathVariable String namespace,
                                             @PathVariable String slug,
                                             @PathVariable String version) {
        return pluginInstallDocService.renderInstallDoc(namespace, slug, version)
                .map(this::markdownResponse)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 获取最新上架版本的安装文档。
     */
    @GetMapping(PluginMarketContract.INSTALL_DOC_PATH_PREFIX + "{namespace}/{slug}.md")
    public ResponseEntity<byte[]> installDocLatest(@PathVariable String namespace,
                                                   @PathVariable String slug) {
        return pluginInstallDocService.renderInstallDoc(namespace, slug, null)
                .map(this::markdownResponse)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 构建Markdown响应。
     */
    private ResponseEntity<byte[]> markdownResponse(String markdown) {
        return ResponseEntity.ok()
                .contentType(TEXT_MARKDOWN_UTF8)
                .header(HttpHeaders.CACHE_CONTROL, PluginMarketContract.INSTALL_DOC_CACHE_CONTROL)
                .header("X-Content-Type-Options", "nosniff")
                .body(markdown.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 判断实体标签是否匹配。
     */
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
