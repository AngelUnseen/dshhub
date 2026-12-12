package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;


import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.springframework.stereotype.Component;

/**
 * 把任意目录结构的 zip 内容规范化为 npm tarball（design §4.2 的
 * {@code zip/folder 安全解包后规范化为 npm tarball}）。
 *
 * <p>规范化必须是<b>确定性</b>的：条目按路径排序、mtime 固定为 0、uid/gid 归零、
 * 权限固定 0644，这样同一份上传内容永远得到同一个 sha512，
 * "被扫字节 = 被发字节"才有可复核的判据。
 */
@Component
public class NpmTarballNormalizer {

    private static final String PACKAGE_ROOT = "package/";
    private static final long FIXED_MODIFICATION_TIME = 0L;
    private static final int FIXED_FILE_MODE = 0644;

    public record NormalizedTarball(byte[] bytes, String sha512, int entryCount, long uncompressedBytes) {
    }

    /**
     * @param archive 已通过安全校验的包内容（条目路径为包内相对 POSIX 路径）
     */
    public NormalizedTarball normalize(List<PackageEntry> archive) {
        if (archive == null || archive.isEmpty()) {
            throw new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE", Map.of("reason", "EMPTY_ARCHIVE", "entryPath", ""));
        }
        List<PackageEntry> ordered = new ArrayList<>(archive);
        ordered.sort(Comparator.comparing(PackageEntry::path));
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(sink);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            for (PackageEntry file : ordered) {
                TarArchiveEntry entry = new TarArchiveEntry(PACKAGE_ROOT + file.path());
                entry.setSize(file.size());
                entry.setModTime(FIXED_MODIFICATION_TIME);
                entry.setMode(FIXED_FILE_MODE);
                entry.setUserId(0);
                entry.setGroupId(0);
                entry.setUserName("");
                entry.setGroupName("");
                tar.putArchiveEntry(entry);
                tar.write(file.content());
                tar.closeArchiveEntry();
            }
            tar.finish();
        } catch (IOException e) {
            throw new IllegalStateException("failed to normalize the uploaded package", e);
        }
        byte[] bytes = sink.toByteArray();
        return new NormalizedTarball(bytes, sha512Hex(bytes), ordered.size(),
                PackageEntries.totalBytes(ordered));
    }

    /** npm 完整性/溯源使用的 sha512 十六进制摘要。 */
    public static String sha512Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            byte[] hash = digest.digest(bytes);
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(String.format("%02x", value & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-512 is required for plugin artifacts", e);
        }
    }

    public static String utf8(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
