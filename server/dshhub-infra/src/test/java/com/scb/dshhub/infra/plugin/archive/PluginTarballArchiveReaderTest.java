package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PluginTarballArchiveReaderTest {

    private final PluginTarballArchiveReader reader = new PluginTarballArchiveReader();
    private final PluginPublishProperties limits = new PluginPublishProperties(12, 512, 1024);

    @TempDir
    Path directory;

    @Test
    void indexesWholePackageAndReturnsExactBytesFromSelectedEntry() throws Exception {
        byte[] text = "example\r\n正文\n".getBytes(StandardCharsets.UTF_8);
        Path archive = archive(Map.of("docs/demo.txt", text, "assets/sample.wasm", new byte[] {0, 1}));
        var index = reader.readIndex(archive, limits);

        assertThat(index.entryCount()).isEqualTo(2);
        assertThat(index.totalBytes()).isEqualTo(text.length + 2);
        assertThat(index.entries()).anySatisfy(entry -> {
            assertThat(entry.path()).isEqualTo("assets/sample.wasm");
            assertThat(entry.binary()).isTrue();
        });
        var entry = index.entries().stream().filter(item -> item.path().equals("docs/demo.txt")).findFirst().orElseThrow();
        assertThat(reader.readEntry(archive, entry, limits).bytes()).isEqualTo(text);
    }

    @Test
    void resourceLimitRejectsWholeListing() throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("first.txt", new byte[] {1});
        files.put("second.txt", new byte[] {2});
        Path archive = archive(files);

        var limited = new PluginPublishProperties(1, 512, 1024);
        assertThatThrownBy(() -> reader.readIndex(archive, limited))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_LIMIT_EXCEEDED"));
    }

    @Test
    void doesNotReturnPartialFilesWhenEntryOrTotalByteLimitsAreExceeded() throws Exception {
        var files = Map.of("a.txt", "first".getBytes(StandardCharsets.UTF_8),
                "b.txt", "second".getBytes(StandardCharsets.UTF_8));
        Path archive = archive(files);
        assertThatThrownBy(() -> reader.readIndex(archive, new PluginPublishProperties(12, 5, 1024)))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.details()).containsEntry("limit", "maxSingleFileSize"));
        assertThatThrownBy(() -> reader.readIndex(archive, new PluginPublishProperties(12, 10, 10)))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.details()).containsEntry("limit", "maxPackageSize"));
    }

    @Test
    void marksSensitiveTextWithoutPreventingReview() {
        var result = reader.detectBinary("placeholder".getBytes(StandardCharsets.UTF_8), "config/.env.example");
        assertThat(result.sensitive()).isTrue();
        assertThat(result.binary()).isFalse();
    }

    private Path archive(Map<String, byte[]> entries) throws Exception {
        Path path = directory.resolve("package.tgz");
        try (var sink = Files.newOutputStream(path);
             var gzip = new GzipCompressorOutputStream(sink);
             var tar = new TarArchiveOutputStream(gzip)) {
            for (var file : entries.entrySet()) {
                TarArchiveEntry entry = new TarArchiveEntry("package/" + file.getKey());
                entry.setSize(file.getValue().length);
                tar.putArchiveEntry(entry);
                tar.write(file.getValue());
                tar.closeArchiveEntry();
            }
        }
        return path;
    }
}
