package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import com.scb.dshhub.domain.plugin.validation.BinaryVerdict;
import com.scb.dshhub.domain.plugin.validation.StagedEntryBytes;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainGoneException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.shared.PackageContentFingerprint;
import com.scb.dshhub.infra.plugin.archive.PluginFileClassification;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.storage.StorageAccessException;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * 按行读取版本成员文件：{@code plugin_file} + 对象存储，不再解整包。
 *
 * <p>发布时每个成员文件已经单独落了一个对象并记了 SHA-256，所以浏览只需要两次定位：
 * 先按 {@code versionId} 取清单，再按 {@code storage_key} 取单个文件。整包只留给扫描与代发。
 *
 * <p><b>完整性</b>：读单文件时按行上的 {@code file_size} 与 {@code sha256} 复核，
 * 不符一律 409 且不返回字节——这与整包 sha512 复核是同一套「显示的字节就是登记的字节」的承诺，
 * 只是粒度从整包降到文件。
 *
 * <p>清单不读对象：{@code binary}/{@code sensitive} 先按路径判定（扩展名 + 敏感文件名）。
 * 文本读取时再按内容复核一次，二进制文件由此不会以文本形态外泄。
 */
@Service
public class PluginStoredFileReader {

    private final PluginFileRepository files;
    private final ObjectStorageService objectStorage;

    public PluginStoredFileReader(PluginFileRepository files, ObjectStorageService objectStorage) {
        this.files = Objects.requireNonNull(files);
        this.objectStorage = Objects.requireNonNull(objectStorage);
    }

    /**
     * 行内清单。
     *
     * @return 空表示这个版本没有逐文件行（历史版本），调用方应回退到整包读取
     */
    public Optional<StagedFileListing> listing(PluginVersion version, PluginPublishProperties limits) {
        List<PluginFile> rows = files.findByVersionId(version.getId());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        if (rows.size() > limits.getMaxFileCount()) {
            throw limit("maxFileCount", limits.getMaxFileCount(), rows.size());
        }
        List<StagedFileEntry> entries = new ArrayList<>(rows.size());
        List<PackageContentFingerprint.FileHash> hashes = new ArrayList<>(rows.size());
        long total = 0L;
        for (PluginFile row : rows) {
            long size = row.getFileSize() == null ? 0L : row.getFileSize();
            if (size > limits.getMaxSingleFileSize()) {
                throw limit("maxSingleFileSize", limits.getMaxSingleFileSize(), size);
            }
            total += size;
            if (total > limits.getMaxPackageSize()) {
                throw limit("maxPackageSize", limits.getMaxPackageSize(), total);
            }
            BinaryVerdict verdict = PluginFileClassification.detect(null, row.getFilePath());
            String contentType = row.getContentType() == null || row.getContentType().isBlank()
                    ? verdict.detectedType() : row.getContentType();
            entries.add(new StagedFileEntry(row.getFilePath(), size, verdict.binary(),
                    verdict.sensitive(), row.getId(), row.getSha256(), contentType));
            hashes.add(new PackageContentFingerprint.FileHash(row.getFilePath(), row.getSha256()));
        }
        // 指纹只从行上已有的 sha256 派生，不读对象：清单请求不能变成一次全量下载。
        return Optional.of(new StagedFileListing(version.getId(), version.getSha512(),
                PackageContentFingerprint.compute(hashes), Instant.now(), entries.size(), total,
                limits, List.copyOf(entries)));
    }

    /**
     * 读单个文件并复核指纹。
     *
     * @throws DomainNotFoundException 行不存在（清单与行不同步）
     * @throws DomainGoneException     对象已被清理
     * @throws DomainConflictException 字节与登记的 size/sha256 不符
     */
    public StagedEntryBytes read(PluginVersion version, StagedFileEntry entry, PluginPublishProperties limits) {
        PluginFile row = files.findByVersionIdAndFilePath(version.getId(), entry.path())
                .orElseThrow(() -> new DomainNotFoundException("plugin.error.stagedFileNotFound",
                        "PLUGIN_FILE_NOT_FOUND", Map.of()));
        long expectedSize = row.getFileSize() == null ? 0L : row.getFileSize();
        if (expectedSize > limits.getMaxSingleFileSize()) {
            throw limit("maxSingleFileSize", limits.getMaxSingleFileSize(), expectedSize);
        }
        byte[] bytes = readBounded(version, row, limits);
        if (bytes.length != expectedSize) {
            throw mismatch(version, row, "SIZE", String.valueOf(expectedSize),
                    String.valueOf(bytes.length));
        }
        String actualSha256 = sha256Hex(bytes);
        if (row.getSha256() == null || !row.getSha256().equalsIgnoreCase(actualSha256)) {
            throw mismatch(version, row, "SHA256", prefix(row.getSha256()), prefix(actualSha256));
        }
        BinaryVerdict verdict = PluginFileClassification.detect(bytes, entry.path());
        return new StagedEntryBytes(entry.path(), bytes, verdict.detectedType(), false);
    }

    private byte[] readBounded(PluginVersion version, PluginFile row, PluginPublishProperties limits) {
        int ceiling = (int) Math.min(limits.getMaxSingleFileSize(), Integer.MAX_VALUE - 8L);
        try (InputStream stream = objectStorage.getObject(row.getStorageKey())) {
            byte[] bytes = stream.readNBytes(ceiling + 1);
            if (bytes.length > ceiling) {
                throw limit("maxSingleFileSize", limits.getMaxSingleFileSize(), bytes.length);
            }
            return bytes;
        } catch (StorageAccessException missing) {
            // 对象已被清理：与整包路径同一错误码，前端不需要区分存储粒度。
            throw new DomainGoneException("plugin.error.stagedPackagePurged",
                    "PLUGIN_FILE_PACKAGE_PURGED", Map.of());
        } catch (IOException failure) {
            throw new IllegalStateException("failed to read a stored plugin file", failure);
        }
    }

    private DomainConflictException mismatch(PluginVersion version, PluginFile row, String field,
                                             String expected, String actual) {
        return new DomainConflictException("plugin.error.stagedPackageMismatch",
                "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", Map.of(
                "versionId", version.getId(),
                "filePath", row.getFilePath(),
                "field", field,
                "expectedPrefix", expected,
                "actualPrefix", actual));
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String prefix(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 12 ? value : value.substring(0, 12);
    }

    private static DomainBadRequestException limit(String limit, long expected, long actual) {
        return new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded",
                "PLUGIN_ARCHIVE_LIMIT_EXCEEDED",
                Map.of("limit", limit, "limitValue", expected, "actualValue", actual));
    }
}
