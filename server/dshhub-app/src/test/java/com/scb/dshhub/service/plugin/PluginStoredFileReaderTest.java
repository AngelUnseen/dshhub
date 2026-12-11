package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.StagedEntryBytes;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainGoneException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.storage.StorageAccessException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 行内读取：清单来自 {@code plugin_file}，单文件读对象并复核指纹。
 *
 * <p>这里钉住三条：没有行时返回空（调用方回退整包）、清单的 binary/sensitive 只按路径判定、
 * 字节与登记的 size/sha256 不符时一律 409 且不返回内容。
 */
class PluginStoredFileReaderTest {

    private static final long VERSION_ID = 12L;
    private static final ArchiveLimits LIMITS =
            new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L, 512L * 1024L, 10,
                    8L * 1024L * 1024L);

    private final PluginFileRepository files = mock(PluginFileRepository.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final PluginStoredFileReader reader = new PluginStoredFileReader(files, storage);

    private final PluginVersion version = mock(PluginVersion.class);

    @Test
    @DisplayName("没有逐文件行时返回空，调用方据此回退整包")
    void emptyWhenTheVersionHasNoRows() {
        when(version.getId()).thenReturn(VERSION_ID);
        when(files.findByVersionId(VERSION_ID)).thenReturn(List.of());

        assertThat(reader.listing(version, LIMITS)).isEmpty();
    }

    @Test
    @DisplayName("清单按路径判定 binary/sensitive，不读对象")
    void listsEntriesFromRowsWithoutTouchingStorage() {
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getSha512()).thenReturn("s".repeat(128));
        PluginFile readme = row("README.md", 10);
        PluginFile logo = row("logo.png", 20);
        PluginFile env = row(".env", 3);
        when(files.findByVersionId(VERSION_ID)).thenReturn(List.of(readme, logo, env));

        StagedFileListing listing = reader.listing(version, LIMITS).orElseThrow();

        assertThat(listing.versionId()).isEqualTo(VERSION_ID);
        assertThat(listing.entryCount()).isEqualTo(3);
        assertThat(listing.totalBytes()).isEqualTo(33L);
        assertThat(listing.entries())
                .extracting(StagedFileEntry::path, StagedFileEntry::binary, StagedFileEntry::sensitive)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("README.md", false, false),
                        org.assertj.core.groups.Tuple.tuple("logo.png", true, false),
                        org.assertj.core.groups.Tuple.tuple(".env", false, true));
    }

    @Test
    @DisplayName("条目数超过上限的清单直接拒绝，不返回半份")
    void rejectsAnOversizedListing() {
        when(version.getId()).thenReturn(VERSION_ID);
        ArchiveLimits tight =
                new ArchiveLimits(1, 1_000L, 1_000L, 100L, 10, 1_000L);
        PluginFile first = row("a.md", 1);
        PluginFile second = row("b.md", 1);
        when(files.findByVersionId(VERSION_ID)).thenReturn(List.of(first, second));

        assertThatThrownBy(() -> reader.listing(version, tight))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.stagedArchiveLimitExceeded");
    }

    @Test
    @DisplayName("读取单文件：核对 size 与 sha256 后返回内容")
    void readsOneFileAfterVerifyingTheFingerprint() {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        stubRow("docs/a.md", content);
        when(storage.getObject("plugins/12/docs/a.md"))
                .thenAnswer(invocation -> new ByteArrayInputStream(content));

        StagedEntryBytes bytes = reader.read(version, entry("docs/a.md", content.length), LIMITS);

        assertThat(bytes.path()).isEqualTo("docs/a.md");
        assertThat(bytes.bytes()).isEqualTo(content);
        assertThat(bytes.contentType()).isEqualTo("text/plain; charset=utf-8");
    }

    @Test
    @DisplayName("sha256 不符：409，且不返回任何字节")
    void rejectsTamperedContent() {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        stubRow("docs/a.md", content);
        when(storage.getObject("plugins/12/docs/a.md"))
                .thenAnswer(invocation -> new ByteArrayInputStream("HELLO".getBytes()));

        assertThatThrownBy(() -> reader.read(version, entry("docs/a.md", content.length), LIMITS))
                .isInstanceOf(DomainConflictException.class)
                .hasMessageContaining("plugin.error.stagedPackageMismatch");
    }

    @Test
    @DisplayName("体积与登记值不符：409")
    void rejectsSizeDrift() {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        stubRow("docs/a.md", content);
        when(storage.getObject("plugins/12/docs/a.md"))
                .thenAnswer(invocation -> new ByteArrayInputStream("hello!".getBytes()));

        assertThatThrownBy(() -> reader.read(version, entry("docs/a.md", content.length), LIMITS))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    @DisplayName("对象已被清理：410，与整包路径同一个错误码")
    void mapsMissingObjectToGone() {
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        stubRow("docs/a.md", content);
        when(storage.getObject("plugins/12/docs/a.md"))
                .thenThrow(new StorageAccessException("getObject", "plugins/12/docs/a.md", null));

        assertThatThrownBy(() -> reader.read(version, entry("docs/a.md", content.length), LIMITS))
                .isInstanceOf(DomainGoneException.class);
    }

    @Test
    @DisplayName("清单里有、行里没有：404（清单与行不同步）")
    void rejectsUnknownEntry() {
        when(version.getId()).thenReturn(VERSION_ID);
        when(files.findByVersionIdAndFilePath(VERSION_ID, "missing.md")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> reader.read(version, entry("missing.md", 1), LIMITS))
                .isInstanceOf(DomainNotFoundException.class);
    }

    private void stubRow(String path, byte[] content) {
        PluginFile row = row(path, content.length);
        when(row.getSha256()).thenReturn(sha256(content));
        when(row.getStorageKey()).thenReturn("plugins/12/" + path);
        when(version.getId()).thenReturn(VERSION_ID);
        when(files.findByVersionIdAndFilePath(VERSION_ID, path)).thenReturn(Optional.of(row));
    }

    private static PluginFile row(String path, long size) {
        PluginFile row = mock(PluginFile.class);
        when(row.getFilePath()).thenReturn(path);
        when(row.getFileSize()).thenReturn(size);
        return row;
    }

    private static StagedFileEntry entry(String path, long size) {
        return new StagedFileEntry(path, size, false, false);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
