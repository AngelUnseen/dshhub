package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.springframework.stereotype.Component;

/**
 * 上传的 {@code .tgz} / {@code .tar.gz} 的安全读取，与 {@link SafeZipExtractor} 同角色。
 *
 * <p>作者最自然的产物来源就是 {@code npm pack}（本仓库是 {@code bun run build} 之后
 * {@code npm pack}），它给出的正是 tarball。平台既然只收构建产物，就不该逼作者把 tarball
 * 再解一层重新压成 zip——那一步正是「顺手把 lockfile 一起打进去」的来源。
 *
 * <p>与 {@link TarGzPackageReader} 的分工：那个类读的是<b>本站已有制品</b>
 * （{@code package/} 根是 npm 规范化后的既定事实，缺根即拒），属于落库之后的重发与物化；
 * 本类读的是<b>作者刚上传的字节</b>，条目名<b>原样交出</b>，是否 {@code package/} 根、
 * 是否有顶层目录，交给 {@code PluginPackageArchiveExtractor} 的统一归一化决定——
 * 这样「传 zip」与「传 tgz」对同一份内容会算出同一个包内清单，进而同一个 sha512。
 *
 * <p>物理安全与 zip 侧同一条红线：符号链接、硬链接、设备节点/FIFO <b>整包拒绝</b>，
 * 路径穿越与 {@code .git} 由转换层统一拒；三个资源上限的数字判定在
 * {@link BoundedEntryReader}，两条载体共用一份。
 */
@Component
public class SafeTarballExtractor {

    /**
     * 读一份 gzip 压缩的 tar。
     *
     * @param tgzStream       上传的原始字节流，必须是 gzip
     * @param limits          资源上限
     * @param compressedBytes 载体压缩后的字节数，用于压缩比判定
     * @throws LocalizedDomainException 条目不可信（链接、特殊文件）、超限、或根本不是可读的 tgz
     */
    public List<PackageRawFile> read(InputStream tgzStream, ArchiveLimits limits,
                                     long compressedBytes) {
        if (limits == null) {
            throw new IllegalArgumentException("limits must not be null");
        }
        List<PackageRawFile> files = new ArrayList<>();
        long totalBytes = 0L;
        try (TarArchiveInputStream tar =
                     new TarArchiveInputStream(new GzipCompressorInputStream(tgzStream))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                String rawName = entry.getName();
                if (rawName == null || rawName.isBlank() || entry.isDirectory()) {
                    continue;
                }
                if (entry.isSymbolicLink()) {
                    throw unsafe("SYMLINK", rawName);
                }
                if (entry.isLink()) {
                    // 硬链接与符号链接是两种不同的东西，各自给准确的 reason：
                    // 诊断里写错一种，排障的人就会去查一个不存在的符号链接。
                    throw unsafe("HARDLINK", rawName);
                }
                // 设备节点与 FIFO 在只读分发里毫无意义，出现在产物里只可能是构造出来的。
                if (entry.isCharacterDevice() || entry.isBlockDevice() || entry.isFIFO()) {
                    throw unsafe("SPECIAL_FILE", rawName);
                }
                byte[] bytes = BoundedEntryReader.read(tar, limits, totalBytes, compressedBytes);
                totalBytes += bytes.length;
                if (files.size() + 1 > limits.maxEntries()) {
                    throw BoundedEntryReader.entryCountExceeded(limits.maxEntries(), files.size() + 1);
                }
                files.add(new PackageRawFile(rawName, bytes));
            }
        } catch (IOException e) {
            // 不是 gzip、tar 头损坏、条目被截断：都归「读不出来」，与 zip 侧的 UNREADABLE 同形。
            throw unsafe("UNREADABLE", "");
        }
        if (files.isEmpty()) {
            throw unsafe("EMPTY_ARCHIVE", "");
        }
        return files;
    }

    private String sanitizeForMessage(String rawName) {
        String truncated = rawName.length() > 200 ? rawName.substring(0, 200) : rawName;
        return truncated.replaceAll("[\\p{Cntrl}]", "?");
    }

    private LocalizedDomainException unsafe(String reason, String entryPath) {
        return new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE",
                Map.of("reason", reason,
                        "entryPath", entryPath == null ? "" : sanitizeForMessage(entryPath)));
    }
}
