package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;

import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;


import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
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
import org.springframework.stereotype.Component;

/**
 * 规范化 npm tarball 的受控读取（design §9.1 的 {@code unpack_failed} 口径）。
 *
 * <p>tarball 必须带 {@code package/} 根（npm 打包约定）；缺根、含符号链接/硬链接、
 * 路径穿越或超出上限都整包拒绝。读取只发生在<b>暂存包</b>上，绝不回退去上游或私服取同名同版本。
 */
@Component
public class TarGzPackageReader {

    private static final String PACKAGE_ROOT = "package/";
    private static final byte[] EMPTY = new byte[0];

    public List<PackageEntry> read(Path tarball, PluginPublishProperties limits) {
        if (tarball == null) {
            throw new IllegalArgumentException("tarball must not be null");
        }
        try (InputStream raw = Files.newInputStream(tarball)) {
            return read(raw, limits);
        } catch (IOException e) {
            throw unpackFailed("tarball is not readable");
        }
    }

    public List<PackageEntry> read(InputStream tarballStream, PluginPublishProperties limits) {
        Map<String, PackageEntry> collected = new LinkedHashMap<>();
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
                if (collected.size() + 1 > limits.getMaxFileCount()) {
                    throw limitExceeded("maxFileCount", limits.getMaxFileCount(), collected.size() + 1);
                }
                byte[] bytes = readEntry(tar, path, limits, totalBytes);
                totalBytes += bytes.length;
                collected.putIfAbsent(path,
                        new PackageEntry(path, bytes, bytes.length, PackageEntries.contentTypeOf(path)));
            }
        } catch (IOException e) {
            throw unpackFailed("tarball is not a readable gzip stream");
        }
        if (collected.isEmpty()) {
            throw unpackFailed("tarball has no package content");
        }
        List<PackageEntry> files = new ArrayList<>(collected.values());
        return files;
    }

    private byte[] readEntry(TarArchiveInputStream tar, String path, PluginPublishProperties limits,
                             long totalSoFar) throws IOException {
        long size = 0L;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = tar.read(chunk)) != -1) {
            size += read;
            if (size > limits.getMaxSingleFileSize()) {
                throw new DomainPayloadTooLargeException("plugin.error.archiveTooLarge", "PLUGIN_ARCHIVE_TOO_LARGE", Map.of("actualBytes", size, "limitBytes", limits.getMaxSingleFileSize()));
            }
            if (totalSoFar + size > limits.getMaxPackageSize()) {
                throw limitExceeded("maxPackageSize", limits.getMaxPackageSize(),
                        totalSoFar + size);
            }
            buffer.write(chunk, 0, read);
        }
        return buffer.size() == 0 ? EMPTY : buffer.toByteArray();
    }

    private LocalizedDomainException unpackFailed(String reason) {
        return new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE", Map.of("reason", "UNPACK_FAILED", "entryPath", reason));
    }

    private LocalizedDomainException unsafe(String reason, String entryPath) {
        return new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE", Map.of("reason", reason, "entryPath", entryPath == null ? "" : entryPath));
    }

    private LocalizedDomainException limitExceeded(String limitName, long limitValue, long actualValue) {
        return new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded", "PLUGIN_ARCHIVE_LIMIT_EXCEEDED", Map.of("limit", limitName, "limitValue", limitValue, "actualValue", actualValue));
    }
}
