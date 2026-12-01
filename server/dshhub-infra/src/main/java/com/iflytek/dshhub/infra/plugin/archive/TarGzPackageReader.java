package com.iflytek.dshhub.infra.plugin.archive;

import com.iflytek.dshhub.domain.plugin.ArchiveLimits;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginErrorGuidance;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

/**
 * 规范化 npm tarball 的受控读取（design §9.1 的 {@code unpack_failed} 口径）。
 *
 * <p>tarball 必须带 {@code package/} 根（npm 打包约定）；缺根、含符号链接/硬链接、
 * 路径穿越或超出上限都整包拒绝。读取只发生在<b>暂存包</b>上，绝不回退去上游或私服取同名同版本。
 */
public class TarGzPackageReader {

    private static final String PACKAGE_ROOT = "package/";
    private static final byte[] EMPTY = new byte[0];

    public PackageArchive read(Path tarball, ArchiveLimits limits) {
        if (tarball == null) {
            throw new IllegalArgumentException("tarball must not be null");
        }
        try (InputStream raw = Files.newInputStream(tarball)) {
            return read(raw, limits);
        } catch (IOException e) {
            throw unpackFailed("tarball is not readable");
        }
    }

    public PackageArchive read(InputStream tarballStream, ArchiveLimits limits) {
        Map<String, PackageArchive.File> collected = new LinkedHashMap<>();
        long totalBytes = 0L;
        try (TarArchiveInputStream tar =
                     new TarArchiveInputStream(new GzipCompressorInputStream(tarballStream))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                String name = entry.getName();
                if (name == null || name.isBlank() || entry.isDirectory()) {
                    continue;
                }
                if (entry.isSymbolicLink() || entry.isLink()) {
                    throw unsafe("SYMLINK", name);
                }
                // 设备节点与 FIFO 在只读扫描里毫无意义，出现在发布物里只可能是构造出来的：
                // 与符号链接同一条 PLUGIN_ARCHIVE_UNSAFE 路径整包拒绝，绝不"跳过继续"。
                if (entry.isCharacterDevice() || entry.isBlockDevice() || entry.isFIFO()) {
                    throw unsafe("SPECIAL_FILE", name);
                }
                if (!name.startsWith(PACKAGE_ROOT)) {
                    throw unpackFailed("tarball entry is outside the package/ root");
                }
                String path = name.substring(PACKAGE_ROOT.length()).replaceAll("/{2,}", "/");
                if (path.isBlank()) {
                    continue;
                }
                if (path.contains("..") || path.startsWith("/") || path.indexOf('\0') >= 0) {
                    throw unsafe("PATH_TRAVERSAL", path);
                }
                if (collected.size() + 1 > limits.maxEntries()) {
                    throw limitExceeded("maxEntries", limits.maxEntries(), collected.size() + 1);
                }
                byte[] bytes = readEntry(tar, path, limits, totalBytes);
                totalBytes += bytes.length;
                collected.putIfAbsent(path, new PackageArchive.File(path, bytes));
            }
        } catch (IOException e) {
            throw unpackFailed("tarball is not a readable gzip stream");
        }
        if (collected.isEmpty()) {
            throw unpackFailed("tarball has no package content");
        }
        List<PackageArchive.File> files = new ArrayList<>(collected.values());
        return new PackageArchive(files);
    }

    private byte[] readEntry(TarArchiveInputStream tar, String path, ArchiveLimits limits,
                             long totalSoFar) throws IOException {
        long size = 0L;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = tar.read(chunk)) != -1) {
            size += read;
            if (size > limits.maxEntryBytes()) {
                throw new PluginApiException("PLUGIN_ARCHIVE_TOO_LARGE", "plugin.error.archiveTooLarge",
                        Map.of("actualBytes", size, "limitBytes", limits.maxEntryBytes(),
                                PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_ARCHIVE.code()));
            }
            if (totalSoFar + size > limits.maxUncompressedBytes()) {
                throw limitExceeded("maxUncompressedBytes", limits.maxUncompressedBytes(),
                        totalSoFar + size);
            }
            buffer.write(chunk, 0, read);
        }
        return buffer.size() == 0 ? EMPTY : buffer.toByteArray();
    }

    private PluginApiException unpackFailed(String reason) {
        return new PluginApiException("PLUGIN_ARCHIVE_UNSAFE", "plugin.error.archiveUnsafe",
                Map.of("reason", "UNPACK_FAILED", "entryPath", reason, PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_ARCHIVE.code()));
    }

    private PluginApiException unsafe(String reason, String entryPath) {
        return new PluginApiException("PLUGIN_ARCHIVE_UNSAFE", "plugin.error.archiveUnsafe",
                Map.of("reason", reason, "entryPath", entryPath == null ? "" : entryPath,
                        PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_ARCHIVE.code()));
    }

    private PluginApiException limitExceeded(String limitName, long limitValue, long actualValue) {
        return new PluginApiException("PLUGIN_ARCHIVE_LIMIT_EXCEEDED",
                "plugin.error.stagedArchiveLimitExceeded",
                Map.of("limit", limitName, "limitValue", limitValue, "actualValue", actualValue,
                        PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
    }
}
