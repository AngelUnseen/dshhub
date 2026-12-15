package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginOwnerAccessPolicy;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVisibilityChecker;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.plugin.service.PluginLifecycleProjectionService;
import com.scb.dshhub.domain.plugin.source.PluginDistributionSourceResolver;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.storage.StorageAccessException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 插件成员文件读取：与技能侧 SkillQueryService 同一口径。
 *
 * <p>只认 {@code plugin_file} 行 + 对象存储：行与对象都存在即可读，不校验摘要；
 * 缺失按 400 文件不存在返回；清单只列对象仍存在的行。
 */
class PluginQueryServiceFileTest {

    private static final Long VERSION_ID = 12L;
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private final PluginFileRepository files = mock(PluginFileRepository.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private PluginQueryService service;
    private PluginVersion version;

    @BeforeEach
    void setUp() {
        service = new PluginQueryService(
                mock(PluginRepository.class), versions, files, storage,
                mock(NamespaceRepository.class), mock(PluginDistributionSourceResolver.class),
                new PluginPublicUrlBuilder("https://hub.example", "/"),
                mock(PluginIconStorePort.class), Clock.fixed(NOW, ZoneOffset.UTC),
                mock(PluginOwnerDisplayNames.class),
                new PluginLifecycleProjectionService(versions, mock(PluginPublicationTaskRepository.class),
                        new ObjectMapper()),
                mock(ReviewTaskRepository.class), new PluginVisibilityChecker(),
                mock(PluginOwnerAccessPolicy.class));
        version = mock(PluginVersion.class);
        when(version.getId()).thenReturn(VERSION_ID);
    }

    @Test
    @DisplayName("清单只列对象仍存在的行，不解对象、不校验摘要")
    void listsRowsWhoseObjectsStillExist() {
        PluginFile readme = row("README.md", 10, "text/markdown", "sha-1", "plugins/12/README.md");
        PluginFile logo = row("logo.png", 20, null, "sha-2", "plugins/12/logo.png");
        PluginFile gone = row("gone.txt", 5, "text/plain", "sha-3", "plugins/12/gone.txt");
        when(files.findByVersionId(VERSION_ID)).thenReturn(List.of(readme, logo, gone));
        when(storage.exists("plugins/12/README.md")).thenReturn(true);
        when(storage.exists("plugins/12/logo.png")).thenReturn(true);
        when(storage.exists("plugins/12/gone.txt")).thenReturn(false);

        List<PluginFile> listing = service.listFiles(version);

        assertThat(listing).extracting(PluginFile::getFilePath)
                .containsExactly("README.md", "logo.png");
        verify(storage, never()).getObject(anyString());
    }

    @Test
    @DisplayName("读单文件：返回对象原始内容，不按行上 sha256/size 复核")
    void readsStoredBytesWithoutRecheckingFingerprint() {
        byte[] stored = "WORLD!".getBytes(StandardCharsets.UTF_8);
        PluginFile row = row("docs/a.md", 5, "text/plain", "sha-of-hello", "plugins/12/docs/a.md");
        when(files.findByVersionIdAndFilePath(VERSION_ID, "docs/a.md")).thenReturn(Optional.of(row));
        when(storage.exists("plugins/12/docs/a.md")).thenReturn(true);
        when(storage.getObject("plugins/12/docs/a.md"))
                .thenAnswer(invocation -> new ByteArrayInputStream(stored));

        byte[] content = service.getFileContentByVersionId(VERSION_ID, "docs/a.md");

        assertThat(content).isEqualTo(stored);
    }

    @Test
    @DisplayName("行不存在：400 文件不存在（与技能侧同口径）")
    void rejectsMissingRowWith400() {
        when(files.findByVersionIdAndFilePath(VERSION_ID, "missing.md")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getFileContentByVersionId(VERSION_ID, "missing.md"))
                .isInstanceOfSatisfying(DomainBadRequestException.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(400);
                    assertThat(failure.errorCode()).isEqualTo("PLUGIN_FILE_NOT_FOUND");
                    assertThat(failure.messageCode()).isEqualTo("error.plugin.fileNotFound");
                    assertThat(failure.messageArgs()).containsExactly("missing.md");
                });
        verifyNoInteractions(storage);
    }

    @Test
    @DisplayName("对象不存在：400 文件不存在（与技能侧同口径）")
    void rejectsMissingObjectWith400() {
        PluginFile row = row("docs/a.md", 5, "text/plain", "sha", "plugins/12/docs/a.md");
        when(files.findByVersionIdAndFilePath(VERSION_ID, "docs/a.md")).thenReturn(Optional.of(row));
        when(storage.exists("plugins/12/docs/a.md")).thenReturn(false);

        assertThatThrownBy(() -> service.getFileContentByVersionId(VERSION_ID, "docs/a.md"))
                .isInstanceOfSatisfying(DomainBadRequestException.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(400);
                    assertThat(failure.errorCode()).isEqualTo("PLUGIN_FILE_NOT_FOUND");
                    assertThat(failure.messageCode()).isEqualTo("error.plugin.fileNotFound");
                    assertThat(failure.messageArgs()).containsExactly("docs/a.md");
                });
        verify(storage, never()).getObject(anyString());
    }

    @Test
    @DisplayName("读取时对象突然消失：同样 400 文件不存在")
    void mapsStorageFailureTo400NotFound() {
        PluginFile row = row("docs/a.md", 5, "text/plain", "sha", "plugins/12/docs/a.md");
        when(files.findByVersionIdAndFilePath(VERSION_ID, "docs/a.md")).thenReturn(Optional.of(row));
        when(storage.exists("plugins/12/docs/a.md")).thenReturn(true);
        when(storage.getObject("plugins/12/docs/a.md"))
                .thenThrow(new StorageAccessException("getObject", "plugins/12/docs/a.md", null));

        assertThatThrownBy(() -> service.getFileContentByVersionId(VERSION_ID, "docs/a.md"))
                .isInstanceOfSatisfying(DomainBadRequestException.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo("PLUGIN_FILE_NOT_FOUND");
                    assertThat(failure.messageCode()).isEqualTo("error.plugin.fileNotFound");
                });
    }

    @Test
    @DisplayName("路径语法非法：400 PLUGIN_FILE_PATH_INVALID，不查行")
    void rejectsUnsafePathSyntaxBeforeRepository() {
        assertThatThrownBy(() -> service.getFileContentByVersionId(VERSION_ID, "../../etc/passwd"))
                .isInstanceOfSatisfying(DomainBadRequestException.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo("PLUGIN_FILE_PATH_INVALID");
                    assertThat(failure.messageCode()).isEqualTo("error.plugin.file.pathInvalid");
                });
        verifyNoInteractions(files, storage);
    }

    @Test
    @DisplayName("审核预览超过 256 KiB：400 拒绝，不读对象")
    void previewRejectsFileAbovePreviewLimit() {
        PluginFile row = row("docs/big.md", 256 * 1024 + 1, "text/plain", "sha", "plugins/12/docs/big.md");
        when(files.findByVersionIdAndFilePath(VERSION_ID, "docs/big.md")).thenReturn(Optional.of(row));
        when(storage.exists("plugins/12/docs/big.md")).thenReturn(true);

        assertThatThrownBy(() -> service.getFilePreviewContentByVersionId(VERSION_ID, "docs/big.md"))
                .isInstanceOfSatisfying(DomainBadRequestException.class, failure ->
                        assertThat(failure.messageCode()).isEqualTo("error.plugin.file.previewTooLarge"));
        verify(storage, never()).getObject(anyString());
    }

    @Test
    @DisplayName("审核预览在上限内：返回内容")
    void previewReadsFileWithinLimit() {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        PluginFile row = row("docs/a.md", content.length, "text/plain", "sha", "plugins/12/docs/a.md");
        when(files.findByVersionIdAndFilePath(VERSION_ID, "docs/a.md")).thenReturn(Optional.of(row));
        when(storage.exists("plugins/12/docs/a.md")).thenReturn(true);
        when(storage.getObject("plugins/12/docs/a.md"))
                .thenAnswer(invocation -> new ByteArrayInputStream(content));

        byte[] preview = service.getFilePreviewContentByVersionId(VERSION_ID, "docs/a.md");

        assertThat(preview).isEqualTo(content);
    }

    private static PluginFile row(String path, long size, String contentType, String sha256, String storageKey) {
        PluginFile row = mock(PluginFile.class);
        when(row.getId()).thenReturn(21L);
        when(row.getFilePath()).thenReturn(path);
        when(row.getFileSize()).thenReturn(size);
        when(row.getContentType()).thenReturn(contentType);
        when(row.getSha256()).thenReturn(sha256);
        when(row.getStorageKey()).thenReturn(storageKey);
        return row;
    }
}
