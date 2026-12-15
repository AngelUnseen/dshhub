package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;

import com.scb.dshhub.domain.shared.exception.DomainGoneException;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;


import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.BinaryVerdict;
import com.scb.dshhub.domain.plugin.validation.PluginArchiveReaderPort;
import com.scb.dshhub.domain.plugin.validation.StagedEntryBytes;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.springframework.stereotype.Component;

@Component
public class PluginTarballArchiveReader implements PluginArchiveReaderPort {

    private static final int SAMPLE_BYTES = PluginFileClassification.SAMPLE_BYTES;
    private static final String ROOT = "package/";
    private static final Pattern DOS_NAME = Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?");

    @Override
    public StagedFileListing readIndex(Path tarball, ArchiveLimits limits) {
        return traverse(tarball, limits, null).listing();
    }

    @Override
    public StagedEntryBytes readEntry(Path tarball, StagedFileEntry expected, ArchiveLimits limits) {
        StagedEntryBytes content = traverse(tarball, limits, expected).content();
        if (content == null) {
            throw new DomainNotFoundException("plugin.error.stagedFileNotFound", "PLUGIN_FILE_NOT_FOUND", Map.of());
        }
        return content;
    }

    private Traversal traverse(Path tarball, ArchiveLimits limits, StagedFileEntry expected) {
        var entries = new ArrayList<StagedFileEntry>();
        var seen = new HashSet<String>();
        long total = 0;
        int count = 0;
        StagedEntryBytes content = null;
        try (var raw = Files.newInputStream(tarball);
             var gzip = new GzipCompressorInputStream(raw);
             var bounded = new BoundedStream(gzip,
                     Math.addExact(limits.maxUncompressedBytes(), (limits.maxEntries() + 2L) * 1024));
             var tar = new TarArchiveInputStream(bounded, StandardCharsets.UTF_8.name())) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                String path = entryPath(entry);
                if (path.isEmpty()) {
                    continue;
                }
                count++;
                if (count > limits.maxEntries()) {
                    throw limit("maxEntries", limits.maxEntries(), count);
                }
                if (!seen.add(path)) {
                    throw unsafe("DUPLICATE_ENTRY");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                if (!entry.isFile() || entry.isSparse() || !tar.canReadEntryData(entry)) {
                    throw unsafe("SPECIAL_FILE");
                }
                long size = entry.getSize();
                if (size < 0 || size > limits.maxEntryBytes() || size > Integer.MAX_VALUE) {
                    throw limit("maxEntryBytes", limits.maxEntryBytes(), size);
                }
                if (size > limits.maxUncompressedBytes() - total) {
                    throw limit("maxUncompressedBytes", limits.maxUncompressedBytes(), total + size);
                }
                total += size;
                long compressedStart = gzip.getCompressedCount();
                boolean selected = expected != null && expected.path().equals(path);
                if (selected && expected.size() != size) {
                    throw unsafe("ENTRY_SIZE_CHANGED");
                }
                int prefixSize = (int) (selected ? size : Math.min(size, SAMPLE_BYTES));
                byte[] prefix = readExactly(tar, prefixSize);
                // 历史版本没有逐文件行，清单仍需返回与技能侧同形的 sha256；
                // 索引遍历时顺带按条目字节算摘要，避免清单请求再读一次整包。
                MessageDigest digest = sha256Digest();
                digest.update(prefix);
                long remaining = size - prefixSize;
                if (remaining > 0) {
                    byte[] buffer = new byte[(int) Math.min(SAMPLE_BYTES, remaining)];
                    while (remaining > 0) {
                        int read = tar.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (read < 0) {
                            throw unsafe("UNPACK_FAILED");
                        }
                        digest.update(buffer, 0, read);
                        remaining -= read;
                    }
                }
                long compressedBytes = gzip.getCompressedCount() - compressedStart;
                if (size > limits.bombEntryThresholdBytes() && size > 100 * (compressedBytes + SAMPLE_BYTES)) {
                    throw limit("entryRatio", 100, size / Math.max(1, compressedBytes));
                }
                BinaryVerdict verdict = detectBinary(prefix, path);
                if (expected == null) {
                    entries.add(new StagedFileEntry(path, size, verdict.binary(), verdict.sensitive(),
                            null, HexFormat.of().formatHex(digest.digest()), verdict.detectedType()));
                } else if (selected) {
                    content = new StagedEntryBytes(path, prefix, verdict.detectedType(), false);
                    break;
                }
            }
            if (expected == null && total > (long) limits.maxRatio() * Math.max(1, gzip.getCompressedCount())) {
                throw limit("maxRatio", limits.maxRatio(), total / Math.max(1, gzip.getCompressedCount()));
            }
        } catch (NoSuchFileException exception) {
            throw new DomainGoneException("plugin.error.stagedPackagePurged", "PLUGIN_FILE_PACKAGE_PURGED", Map.of());
        } catch (IOException | IllegalArgumentException exception) {
            throw unsafe("UNPACK_FAILED");
        }
        return new Traversal(new StagedFileListing(null, null, Instant.now(),
                entries.size(), total, limits, List.copyOf(entries)), content);
    }

    private static byte[] readExactly(InputStream in, int size) throws IOException {
        byte[] bytes = new byte[size];
        int offset = 0;
        while (offset < size) {
            int read = in.read(bytes, offset, size - offset);
            if (read < 0) {
                throw unsafe("UNPACK_FAILED");
            }
            offset += read;
        }
        return bytes;
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 digest is unavailable", failure);
        }
    }

    private String entryPath(TarArchiveEntry entry) {
        if (entry.isSymbolicLink() || entry.isLink()) {
            throw unsafe("SYMLINK");
        }
        String name = entry.getName();
        if (entry.isDirectory() && (name.equals("package") || name.equals(ROOT))) {
            return "";
        }
        if (!name.startsWith(ROOT)) {
            throw unsafe("ABSOLUTE_PATH");
        }
        String path = name.substring(ROOT.length());
        if (entry.isDirectory() && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.isEmpty() || path.chars().anyMatch(c -> c == '\\' || c == ':' || c == '%' || Character.isISOControl(c))) {
            throw unsafe("PATH_TRAVERSAL");
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw unsafe("PATH_TRAVERSAL");
            }
            if (DOS_NAME.matcher(segment).matches()) {
                throw unsafe("DOS_NAME");
            }
        }
        return path;
    }

    /** {@inheritDoc} 判定规则与逐文件读取共用 {@link PluginFileClassification}。 */
    @Override
    public BinaryVerdict detectBinary(byte[] head, String path) {
        return PluginFileClassification.detect(head, path);
    }

    private static LocalizedDomainException unsafe(String reason) {
        return new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE", Map.of("reason", reason));
    }

    private static LocalizedDomainException limit(String limit, long expected, long actual) {
        return new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded", "PLUGIN_ARCHIVE_LIMIT_EXCEEDED", Map.of("limit", limit, "limitValue", expected, "actualValue", actual));
    }

    private record Traversal(StagedFileListing listing, StagedEntryBytes content) {
    }

    private static final class BoundedStream extends FilterInputStream {

        private final long limit;
        private long count;

        private BoundedStream(InputStream source, long limit) {
            super(source);
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value >= 0) charge(1);
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int read = super.read(bytes, offset, length);
            if (read > 0) charge(read);
            return read;
        }

        @Override
        public long skip(long length) throws IOException {
            long skipped = super.skip(Math.min(length, limit - count + 1));
            charge(skipped);
            return skipped;
        }

        private void charge(long length) {
            count += length;
            if (count > limit) throw limit("tarStreamBytes", limit, count);
        }
    }
}
