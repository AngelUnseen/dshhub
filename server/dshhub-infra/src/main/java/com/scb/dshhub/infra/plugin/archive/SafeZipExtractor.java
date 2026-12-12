package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.springframework.stereotype.Component;

/**
 * zip 上传的安全读取（design §7.6 第一层）。
 *
 * <p>只负责「物理安全」这三件事：符号链接整包拒绝、压缩比失控整包拒绝、读取时按资源上限
 * 防爆内存。三条都必须边读边判——等条目进了堆再判就已经晚了。命中任一条都<b>整包拒绝</b>
 * （不跳过继续、不截断），因为"跳过继续"会把恶意条目变成静默丢失。
 *
 * <p>路径归一化、系统垃圾跳过、{@code .git} 拒绝与
 * {@link com.scb.dshhub.domain.shared.validation.PackageEntry} 构造<b>不在这里</b>：
 * 它们由 {@code PluginPackageArchiveExtractor#toEntries} 统一做，git 来源与 zip 来源
 * 才不会有第二套结论。本类产出 {@link PackageRawFile}——载体里原始的条目名与字节，
 * 一个字都不改写（反斜杠、{@code ./} 前缀、{@code //} 留给转换层按 Windows 打包习惯修正）。
 */
@Component
public class SafeZipExtractor {

    public List<PackageRawFile> read(InputStream zipStream, ArchiveLimits limits, long compressedBytes) {
        if (limits == null) {
            throw new IllegalArgumentException("limits must not be null");
        }
        List<PackageRawFile> files = new ArrayList<>();
        long totalBytes = 0L;
        try (ZipArchiveInputStream zip = new ZipArchiveInputStream(zipStream)) {
            ZipArchiveEntry entry;
            while ((entry = zip.getNextZipEntry()) != null) {
                String rawName = entry.getName();
                if (rawName == null || rawName.isBlank()) {
                    continue;
                }
                if (entry.isDirectory() || rawName.endsWith("/") || rawName.endsWith("\\")) {
                    continue;
                }
                if (entry.isUnixSymlink()) {
                    // 注意（已实测）：流式读只解析 local header，unix 属性位在 central directory 里，
                    // 所以对本类读到的条目这条判定目前不会命中——升级为真生效需要改读 central directory。
                    // 保留判定并原样搬过来，是为了不丢这条红线，也避免"看着有检查其实没有"再被忽略。
                    throw unsafe("SYMLINK", rawName);
                }
                byte[] bytes = readEntry(zip, rawName, limits, totalBytes, compressedBytes);
                totalBytes += bytes.length;
                if (files.size() + 1 > limits.maxEntries()) {
                    throw limitExceeded("maxEntries", limits.maxEntries(), files.size() + 1);
                }
                files.add(new PackageRawFile(rawName, bytes));
            }
        } catch (IOException e) {
            throw new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE", Map.of("reason", "UNREADABLE", "entryPath", ""));
        }
        if (files.isEmpty()) {
            throw new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE", Map.of("reason", "EMPTY_ARCHIVE", "entryPath", ""));
        }
        return files;
    }

    private byte[] readEntry(ZipArchiveInputStream zip, String path, ArchiveLimits limits,
                             long totalSoFar, long compressedBytes) throws IOException {
        long declared = 0L;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = zip.read(chunk)) != -1) {
            declared += read;
            if (declared > limits.maxEntryBytes()) {
                throw tooLarge(declared, limits.maxEntryBytes());
            }
            if (totalSoFar + declared > limits.maxUncompressedBytes()) {
                throw limitExceeded("maxUncompressedBytes", limits.maxUncompressedBytes(),
                        totalSoFar + declared);
            }
            buffer.write(chunk, 0, read);
        }
        if (compressedBytes > 0 && limits.maxRatio() > 0) {
            long expanded = totalSoFar + declared;
            if (expanded / Math.max(compressedBytes, 1) > limits.maxRatio()) {
                throw limitExceeded("maxRatio", limits.maxRatio(),
                        expanded / Math.max(compressedBytes, 1));
            }
        }
        // 空文件是合法内容（占位文件、空的 .npmignore 都真实存在），不再整包拒绝。
        return buffer.toByteArray();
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

    private LocalizedDomainException tooLarge(long actual, long limit) {
        return new DomainPayloadTooLargeException("plugin.error.archiveTooLarge", "PLUGIN_ARCHIVE_TOO_LARGE", Map.of("actualBytes", actual, "limitBytes", limit));
    }

    private LocalizedDomainException limitExceeded(String limitName, long limitValue, long actualValue) {
        return new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded", "PLUGIN_ARCHIVE_LIMIT_EXCEEDED", Map.of("limit", limitName, "limitValue", limitValue, "actualValue", actualValue));
    }
}
