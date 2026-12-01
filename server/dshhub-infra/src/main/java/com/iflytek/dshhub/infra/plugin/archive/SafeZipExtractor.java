package com.iflytek.dshhub.infra.plugin.archive;

import com.iflytek.dshhub.domain.plugin.ArchiveLimits;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginErrorGuidance;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;

/**
 * zip 上传的安全解包（design §7.6 第一层）。
 *
 * <p>四条红线：路径穿越、绝对路径/盘符/反斜杠/NUL、符号链接或硬链接、超出资源上限。
 * 任一条命中都<b>整包拒绝</b>（不跳过继续、不截断），因为"跳过继续"会把恶意条目变成静默丢失。
 */
public class SafeZipExtractor {

    private static final Set<String> SKIPPED_PREFIXES = Set.of("__MACOSX/", ".DS_Store");

    public PackageArchive extract(InputStream zipStream, ArchiveLimits limits, long compressedBytes) {
        if (limits == null) {
            throw new IllegalArgumentException("limits must not be null");
        }
        Map<String, PackageArchive.File> collected = new LinkedHashMap<>();
        long totalBytes = 0L;
        try (ZipArchiveInputStream zip = new ZipArchiveInputStream(zipStream)) {
            ZipArchiveEntry entry;
            while ((entry = zip.getNextZipEntry()) != null) {
                String rawName = entry.getName();
                if (rawName == null || rawName.isBlank()) {
                    continue;
                }
                if (entry.isDirectory() || rawName.endsWith("/")) {
                    continue;
                }
                if (isSkippedMetadata(rawName)) {
                    continue;
                }
                if (entry.isUnixSymlink()) {
                    throw unsafe("SYMLINK", rawName);
                }
                String path = normalizeAndValidate(rawName);
                if (path.startsWith(".git/") || path.equals(".git")) {
                    throw unsafe("GIT_DIRECTORY", path);
                }
                byte[] bytes = readEntry(zip, path, limits, totalBytes, compressedBytes);
                totalBytes += bytes.length;
                if (collected.size() + 1 > limits.maxEntries()) {
                    throw limitExceeded("maxEntries", limits.maxEntries(), collected.size() + 1);
                }
                collected.putIfAbsent(path, new PackageArchive.File(path, bytes));
            }
        } catch (IOException e) {
            throw new PluginApiException("PLUGIN_ARCHIVE_UNSAFE", "plugin.error.archiveUnsafe",
                    Map.of("reason", "UNREADABLE", "entryPath", "", PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_ARCHIVE.code()));
        }
        if (collected.isEmpty()) {
            throw new PluginApiException("PLUGIN_ARCHIVE_UNSAFE", "plugin.error.archiveUnsafe",
                    Map.of("reason", "EMPTY_ARCHIVE", "entryPath", "", PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_ARCHIVE.code()));
        }
        List<PackageArchive.File> files = new ArrayList<>(collected.values());
        return new PackageArchive(files);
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
        if (buffer.size() == 0) {
            throw unsafe("EMPTY_ENTRY", path);
        }
        return buffer.toByteArray();
    }

    /**
     * 条目名规范化 + 安全校验：POSIX 分隔、折叠 `//`、拒绝 `..` 段 / 前导 `/` /
     * 盘符 / 反斜杠 / NUL。
     */
    public String normalizeAndValidate(String rawName) {
        if (rawName.indexOf('\0') >= 0) {
            throw unsafe("NUL_BYTE", sanitizeForMessage(rawName));
        }
        if (rawName.indexOf('\\') >= 0) {
            throw unsafe("BACKSLASH", sanitizeForMessage(rawName));
        }
        if (rawName.startsWith("/")) {
            throw unsafe("ABSOLUTE_PATH", rawName);
        }
        if (rawName.length() > 1 && rawName.charAt(1) == ':' && Character.isLetter(rawName.charAt(0))) {
            throw unsafe("DOS_NAME", sanitizeForMessage(rawName));
        }
        String collapsed = rawName.replaceAll("/{2,}", "/");
        while (collapsed.startsWith("./")) {
            collapsed = collapsed.substring(2);
        }
        for (String segment : collapsed.split("/")) {
            if (segment.equals("..")) {
                throw unsafe("PATH_TRAVERSAL", sanitizeForMessage(rawName));
            }
        }
        if (collapsed.isBlank()) {
            throw unsafe("EMPTY_ENTRY", sanitizeForMessage(rawName));
        }
        return collapsed;
    }

    private boolean isSkippedMetadata(String rawName) {
        for (String prefix : SKIPPED_PREFIXES) {
            if (rawName.startsWith(prefix) || rawName.equals(prefix)) {
                return true;
            }
        }
        return false;
    }

    private String sanitizeForMessage(String rawName) {
        String truncated = rawName.length() > 200 ? rawName.substring(0, 200) : rawName;
        return truncated.replaceAll("[\\p{Cntrl}]", "?");
    }

    private PluginApiException unsafe(String reason, String entryPath) {
        return new PluginApiException("PLUGIN_ARCHIVE_UNSAFE", "plugin.error.archiveUnsafe",
                Map.of("reason", reason, "entryPath", entryPath == null ? "" : entryPath,
                        PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_ARCHIVE.code()));
    }

    private PluginApiException tooLarge(long actual, long limit) {
        return new PluginApiException("PLUGIN_ARCHIVE_TOO_LARGE", "plugin.error.archiveTooLarge",
                Map.of("actualBytes", actual, "limitBytes", limit, PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.FIX_ARCHIVE.code()));
    }

    private PluginApiException limitExceeded(String limitName, long limitValue, long actualValue) {
        return new PluginApiException("PLUGIN_ARCHIVE_LIMIT_EXCEEDED",
                "plugin.error.stagedArchiveLimitExceeded",
                Map.of("limit", limitName, "limitValue", limitValue, "actualValue", actualValue,
                        PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
    }
}
