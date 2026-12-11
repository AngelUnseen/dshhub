package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.PackageArchive;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.net.URLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 把一个版本的制品写进对象存储并登记成员文件。
 *
 * <p>与技能侧 {@code SkillPublishService} 写盘那一段同构：<b>逐文件一个对象</b> +
 * <b>整包一个对象</b>，行上只记结果。区别只在键模板——插件侧的键不含 pluginId
 * （见 {@link PluginMarketContract#FILE_KEY_PREFIX}）。
 *
 * <p>失败处理分两层：写对象阶段出错立即删除已写的键；事务回滚则通过同步回调补删，
 * 避免"行没提交、对象留下"的孤儿。两处都只是尽力而为，删不掉时记 warn 交存储侧过期规则。
 */
@Service
public class PluginVersionArtifactWriter {

    private static final Logger log = LoggerFactory.getLogger(PluginVersionArtifactWriter.class);

    /** 写入结果：调用方用它回写版本行。 */
    public record Written(String tarballKey,
                          String sha512,
                          long tarballSizeBytes,
                          int fileCount,
                          long totalSize) {
    }

    private final ObjectStorageService objectStorage;
    private final PluginFileRepository files;

    public PluginVersionArtifactWriter(ObjectStorageService objectStorage, PluginFileRepository files) {
        this.objectStorage = Objects.requireNonNull(objectStorage);
        this.files = Objects.requireNonNull(files);
    }

    /**
     * 写入整包与全部成员文件，并登记 {@code plugin_file} 行。
     *
     * @param versionId 版本 id；键由它决定，因此必须在版本行 flush 之后调用
     * @param tarball   规范化后的整包字节（与 {@code archive} 同源）
     * @param archive   逐文件视图
     */
    public Written write(Long versionId, byte[] tarball, PackageArchive archive) {
        Objects.requireNonNull(versionId, "versionId");
        Objects.requireNonNull(tarball, "tarball");
        Objects.requireNonNull(archive, "archive");

        List<String> uploaded = new ArrayList<>(archive.fileCount() + 1);
        List<PluginFile> rows = new ArrayList<>(archive.fileCount());
        long totalSize = 0L;
        try {
            String tarballKey = PluginMarketContract.tarballObjectKey(versionId);
            upload(tarballKey, tarball, "application/gzip");
            uploaded.add(tarballKey);

            for (PackageArchive.File file : archive.files()) {
                String storageKey = PluginMarketContract.fileObjectKey(versionId, file.path());
                String contentType = contentTypeOf(file.path());
                upload(storageKey, file.bytes(), contentType);
                uploaded.add(storageKey);
                rows.add(new PluginFile(versionId, file.path(), (long) file.size(), contentType,
                        sha256Hex(file.bytes()), storageKey));
                totalSize += file.size();
            }
            files.saveAll(rows);
            registerRollbackCleanup(uploaded);

            return new Written(tarballKey, NpmTarballNormalizer.sha512Hex(tarball), tarball.length,
                    rows.size(), totalSize);
        } catch (RuntimeException failure) {
            deleteQuietly(uploaded);
            throw failure;
        }
    }

    private void upload(String key, byte[] bytes, String contentType) {
        String effective = contentType == null ? "application/octet-stream" : contentType;
        objectStorage.putObject(key, new ByteArrayInputStream(bytes), bytes.length, effective);
    }

    private static String contentTypeOf(String path) {
        try {
            return URLConnection.guessContentTypeFromName(path);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * 事务回滚时删除本次写入的键。
     *
     * <p>只在事务同步活跃时注册；没有事务（例如单元测试直调）时由调用方承担清理责任。
     */
    private void registerRollbackCleanup(List<String> keys) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        List<String> snapshot = List.copyOf(keys);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    deleteQuietly(snapshot);
                }
            }
        });
    }

    private void deleteQuietly(List<String> keys) {
        for (String key : keys) {
            try {
                objectStorage.deleteObject(key);
            } catch (RuntimeException cleanupFailure) {
                log.warn("Failed to delete a rolled-back plugin artifact object");
            }
        }
    }
}
