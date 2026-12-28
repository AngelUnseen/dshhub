package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 制品写入器的键形与登记纪律：一个整包 + 每个成员文件一个对象，行上只记结果。
 */
class PluginVersionArtifactWriterTest {

    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final PluginFileRepository files = mock(PluginFileRepository.class);
    private final PluginVersionArtifactWriter writer =
            new PluginVersionArtifactWriter(storage, files);

    private final byte[] tarball = "tarball-bytes".getBytes(StandardCharsets.UTF_8);
    private final List<PackageEntry> archive = List.of(
            entry("package.json", "{}".getBytes(StandardCharsets.UTF_8)),
            entry("docs/guide.md", "# guide".getBytes(StandardCharsets.UTF_8)));

    @Test
    @DisplayName("整包与成员文件各自一个对象，键按 pluginId 与 versionId 分层")
    void writesOneObjectPerFilePlusTheTarball() {
        PluginVersionArtifactWriter.Written written = writer.write(3L, 7L, tarball, archive);

        verify(storage).putObject(eq("plugin-packages/3/7/package.tgz"), any(InputStream.class),
                eq((long) tarball.length), eq("application/gzip"));
        verify(storage).putObject(eq("plugins/3/7/package.json"), any(InputStream.class), eq(2L), any());
        verify(storage).putObject(eq("plugins/3/7/docs/guide.md"), any(InputStream.class), eq(7L), any());

        assertThat(written.tarballKey()).isEqualTo("plugin-packages/3/7/package.tgz");
        assertThat(written.sha512()).isEqualTo(NpmTarballNormalizer.sha512Hex(tarball));
        assertThat(written.fileCount()).isEqualTo(2);
        assertThat(written.totalSize()).isEqualTo(9L);
    }

    @Test
    @DisplayName("登记的行与对象键一一对应，路径保持包内相对形态")
    void registersRowsWithTheSameKeys() {
        writer.write(3L, 7L, tarball, archive);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Iterable<PluginFile>> captor = ArgumentCaptor.forClass(Iterable.class);
        verify(files).saveAll(captor.capture());
        List<PluginFile> rows = (List<PluginFile>) captor.getValue();

        assertThat(rows).extracting(PluginFile::getFilePath)
                .containsExactly("package.json", "docs/guide.md");
        assertThat(rows).extracting(PluginFile::getStorageKey)
                .containsExactly("plugins/3/7/package.json", "plugins/3/7/docs/guide.md");
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.getVersionId()).isEqualTo(7L);
            assertThat(row.getSha256()).hasSize(64);
            assertThat(row.getFileSize()).isPositive();
        });
    }

    @Test
    @DisplayName("事务回滚时删除本次写入的全部键，提交时不动")
    void cleansUpOnlyOnRollback() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            writer.write(3L, 7L, tarball, archive);
            List<TransactionSynchronization> synchronizations =
                    TransactionSynchronizationManager.getSynchronizations();
            // 整包与逐文件各自登记一次清理（拆分后两者不再是同一份 uploaded），
            // 各自的键互不重叠，回滚时合起来正好覆盖本次写入的全部对象。
            assertThat(synchronizations).hasSize(2);
            synchronizations.forEach(sync ->
                    sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(storage).deleteObject("plugin-packages/3/7/package.tgz");
        verify(storage).deleteObject("plugins/3/7/package.json");
        verify(storage).deleteObject("plugins/3/7/docs/guide.md");
    }

    @Test
    @DisplayName("写对象失败时立即清理已写的键，并把异常抛回调用方")
    void deletesAlreadyWrittenKeysWhenAnUploadFails() {
        org.mockito.Mockito.doThrow(new IllegalStateException("s3 down"))
                .when(storage).putObject(eq("plugins/3/7/docs/guide.md"), any(), anyLong(), any());

        assertThat(org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> writer.write(3L, 7L, tarball, archive)).getMessage()).isEqualTo("s3 down");

        verify(storage).deleteObject("plugin-packages/3/7/package.tgz");
        verify(storage).deleteObject("plugins/3/7/package.json");
        verify(files, never()).saveAll(any());
    }

    private static PackageEntry entry(String path, byte[] bytes) {
        return new PackageEntry(path, bytes, bytes.length, PackageEntries.contentTypeOf(path));
    }
}
