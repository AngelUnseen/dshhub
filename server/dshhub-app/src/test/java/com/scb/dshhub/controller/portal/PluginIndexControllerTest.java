package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.service.plugin.PluginIndexReadCache;
import com.scb.dshhub.service.plugin.PluginIndexService;
import com.scb.dshhub.service.plugin.PluginInstallDocService;
import com.scb.dshhub.storage.ObjectMetadata;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * {@code /dsh/**} 的状态码与头（design §7.1 / §4.4）。
 *
 * <p>硬约束逐条钉住：
 * <ol>
 *   <li><b>绝不 3xx</b>：DSH 客户端会把 30x 当成索引源异常，旧路径（无版本号）必须直接 200；</li>
 *   <li>{@code index.json} 只允许 <b>200 / 304 / 404</b>；</li>
 *   <li>索引与文档都带 {@code X-Content-Type-Options: nosniff}，图标带 1 天缓存；</li>
 *   <li>图标键先按冻结正则校验，非法键不碰对象存储（防路径穿越）。</li>
 * </ol>
 */
class PluginIndexControllerTest {

    private static final byte[] BODY = "{\"format\":1,\"plugins\":[]}".getBytes(StandardCharsets.UTF_8);

    private PluginIndexService indexService;
    private PluginInstallDocService installDocService;
    private ObjectStorageService storage;
    private PluginIndexController controller;

    @BeforeEach
    void setUp() {
        indexService = mock(PluginIndexService.class);
        installDocService = mock(PluginInstallDocService.class);
        storage = mock(ObjectStorageService.class);
        controller = new PluginIndexController(indexService, installDocService, storage, null);
        when(indexService.indexCacheControl())
                .thenReturn(PluginMarketContract.indexCacheControl(
                        PluginMarketContract.INDEX_CACHE_MAX_AGE_SECONDS));
    }

    @Test
    @DisplayName("指针未生成 → 404 + no-store（首次部署前是正常状态）")
    void indexIsNotFoundBeforeTheFirstBuild() {
        when(indexService.currentIndex()).thenReturn(Optional.empty());

        ResponseEntity<byte[]> response = controller.index(null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    }

    @Test
    @DisplayName("有索引 → 200 + ETag + public max-age + nosniff")
    void indexIsServedWithStrongEtagAndCacheControl() {
        when(indexService.currentIndex()).thenReturn(Optional.of(snapshot(3L)));

        ResponseEntity<byte[]> response = controller.index(null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(BODY);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"dsh-gen-3\"");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL))
                .isEqualTo(PluginMarketContract.indexCacheControl(
                        PluginMarketContract.INDEX_CACHE_MAX_AGE_SECONDS));
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getContentType().toString())
                .isEqualTo("application/json;charset=UTF-8");
    }

    @Test
    @DisplayName("If-None-Match 命中 → 304，且仍然带 ETag 与缓存头")
    void indexReturnsNotModifiedOnEtagMatch() {
        when(indexService.currentIndex()).thenReturn(Optional.of(snapshot(3L)));

        ResponseEntity<byte[]> response = controller.index("\"dsh-gen-3\"");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_MODIFIED);
        assertThat(response.getBody()).isNull();
        assertThat(response.getHeaders().getETag()).isEqualTo("\"dsh-gen-3\"");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL))
                .isEqualTo(PluginMarketContract.indexCacheControl(
                        PluginMarketContract.INDEX_CACHE_MAX_AGE_SECONDS));
    }

    @Test
    @DisplayName("If-None-Match 的弱比较：W/ 前缀、逗号列表、* 都算命中")
    void indexAcceptsWeakAndListedEtags() {
        when(indexService.currentIndex()).thenReturn(Optional.of(snapshot(3L)));

        assertThat(controller.index("W/\"dsh-gen-3\"").getStatusCode()).isEqualTo(HttpStatus.NOT_MODIFIED);
        assertThat(controller.index("\"dsh-gen-1\", \"dsh-gen-3\"").getStatusCode())
                .isEqualTo(HttpStatus.NOT_MODIFIED);
        assertThat(controller.index("*").getStatusCode()).isEqualTo(HttpStatus.NOT_MODIFIED);
        assertThat(controller.index("\"dsh-gen-2\"").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(controller.index("  ").getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("图标：非法键直接 404，且不碰对象存储")
    void iconRejectsMalformedKeysWithoutTouchingStorage() {
        assertThat(controller.icon("../../etc/passwd").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.icon("ABCDEF0123456789").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        verify(storage, never()).exists(anyString());
    }

    @Test
    @DisplayName("图标：对象不存在 → 404（缺图标是正常情况，不是 500）")
    void iconIsNotFoundWhenTheObjectIsMissing() {
        when(installDocService.isPublicIcon("dsh/icons/0123456789abcdef.png")).thenReturn(true);
        when(storage.exists("dsh/icons/0123456789abcdef.png")).thenReturn(false);

        assertThat(controller.icon("0123456789abcdef.png").getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("图标：命中 → 200 + 内容类型 + 强制重新验证")
    void iconIsServedWithRevalidation() {
        when(installDocService.isPublicIcon("dsh/icons/0123456789abcdef.svg")).thenReturn(true);
        when(storage.exists("dsh/icons/0123456789abcdef.svg")).thenReturn(true);
        when(storage.getObject("dsh/icons/0123456789abcdef.svg"))
                .thenReturn(new ByteArrayInputStream(new byte[] {1, 2}));
        when(storage.getMetadata("dsh/icons/0123456789abcdef.svg"))
                .thenReturn(new ObjectMetadata(2L, "image/svg+xml", Instant.EPOCH));

        ResponseEntity<byte[]> response = controller.icon("0123456789abcdef.svg");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsExactly(1, 2);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/svg+xml");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL))
                .isEqualTo(PluginMarketContract.ICON_CACHE_CONTROL);
    }

    @Test
    void unavailablePluginIconDoesNotReachObjectStorage() {
        assertThat(controller.icon("0123456789abcdef.png").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(storage, never()).exists(anyString());
    }

    @Test
    @DisplayName("公开头像：非法 pluginId 或文件名直接 404，且不碰对象存储")
    void avatarRejectsMalformedPathWithoutTouchingStorage() {
        assertThat(controller.avatar("../../etc/passwd", "0c981653-eb38-4f21-9a01-000000000001.png")
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.avatar("3", "../../etc/passwd").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(controller.avatar("0", "0c981653-eb38-4f21-9a01-000000000001.png")
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(storage, never()).exists(anyString());
    }

    @Test
    @DisplayName("公开头像：命中 → 200 + 内容类型 + 强制重新验证")
    void avatarIsServedWithRevalidation() {
        String key = "plugin-avatars/3/0c981653-eb38-4f21-9a01-000000000001.png";
        when(installDocService.isPublicIcon(key)).thenReturn(true);
        when(storage.exists(key)).thenReturn(true);
        when(storage.getObject(key)).thenReturn(new ByteArrayInputStream(new byte[] {1, 2}));
        when(storage.getMetadata(key)).thenReturn(new ObjectMetadata(2L, "image/png", Instant.EPOCH));

        ResponseEntity<byte[]> response = controller.avatar("3", "0c981653-eb38-4f21-9a01-000000000001.png");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsExactly(1, 2);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/png");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL))
                .isEqualTo(PluginMarketContract.ICON_CACHE_CONTROL);
    }

    @Test
    void unavailablePluginAvatarDoesNotReachObjectStorage() {
        assertThat(controller.avatar("3", "0c981653-eb38-4f21-9a01-000000000001.png")
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(storage, never()).exists(anyString());
    }

    @Test
    @DisplayName("精确版本安装文档 → 200 text/markdown（UTF-8 字节直出）")
    void installDocIsServedAsMarkdown() {
        when(installDocService.renderInstallDoc("team-a", "hello", "1.0.0"))
                .thenReturn(Optional.of("# 安装\n"));

        ResponseEntity<byte[]> response = controller.installDoc("team-a", "hello", "1.0.0");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).isEqualTo("# 安装\n");
        assertThat(response.getHeaders().getContentType().toString())
                .isEqualTo("text/markdown;charset=UTF-8");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL))
                .isEqualTo(PluginMarketContract.INSTALL_DOC_CACHE_CONTROL);
    }

    @Test
    @DisplayName("YANKED / 不存在版本 → 404，且绝不重定向到最新版")
    void installDocIsNotFoundWithoutRedirecting() {
        when(installDocService.renderInstallDoc("team-a", "hello", "0.9.0")).thenReturn(Optional.empty());

        ResponseEntity<byte[]> response = controller.installDoc("team-a", "hello", "0.9.0");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isNull();
    }

    @Test
    @DisplayName("旧路径（无版本号）→ 直接 200，不 302")
    void legacyInstallDocPathReturnsTwoHundredDirectly() {
        when(installDocService.renderInstallDoc("team-a", "hello", null)).thenReturn(Optional.of("# 最新\n"));

        ResponseEntity<byte[]> response = controller.installDocLatest("team-a", "hello");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isNull();
    }

    @Test
    @DisplayName("全站安装索引文档 → 200")
    void installIndexDocIsServed() {
        when(installDocService.renderIndexDoc()).thenReturn("# 插件索引\n");

        ResponseEntity<byte[]> response = controller.installIndexDoc();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).isEqualTo("# 插件索引\n");
    }

    @Test
    @DisplayName("/dsh/* 的所有响应状态都在 {200, 304, 404} 内（永不 3xx）")
    void dshEndpointsNeverReturnARedirect() {
        when(indexService.currentIndex()).thenReturn(Optional.of(snapshot(1L)));
        when(installDocService.renderIndexDoc()).thenReturn("# x\n");
        when(installDocService.renderInstallDoc(anyString(), anyString(), anyString()))
                .thenReturn(Optional.of("# y\n"));

        List<ResponseEntity<byte[]>> responses = List.of(
                controller.index(null),
                controller.index("\"dsh-gen-1\""),
                controller.installIndexDoc(),
                controller.installDoc("team-a", "hello", "1.0.0"),
                controller.installDocLatest("team-a", "hello"),
                controller.icon("0123456789abcdef.png"));

        assertThat(responses).allSatisfy(response -> {
            int status = response.getStatusCode().value();
            assertThat(status).isIn(200, 304, 404);
            assertThat(response.getHeaders().getFirst(HttpHeaders.LOCATION)).isNull();
        });
    }

    private static PluginIndexReadCache.Snapshot snapshot(long gen) {
        return new PluginIndexReadCache.Snapshot(BODY, PluginMarketContract.deriveEtag(gen), gen,
                Instant.parse("2026-11-25T08:00:00Z"));
    }
}
