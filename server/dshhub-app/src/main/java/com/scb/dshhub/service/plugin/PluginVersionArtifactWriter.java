package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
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
 * <b>整包一个对象</b>，行上只记结果，键同样按 {@code {pluginId}/{versionId}} 分层
 * （见 {@link PluginMarketContract#FILE_KEY_PREFIX} 与
 * {@link PluginMarketContract#PACKAGE_KEY_PREFIX}）：
 * <ul>
 *   <li>逐文件对象 {@code plugins/{pluginId}/{versionId}/{path}} + 一行 {@code plugin_file}；</li>
 *   <li>整包对象 {@code plugin-packages/{pluginId}/{versionId}/package.tgz}，不展开成第二套行。</li>
 * </ul>
 * {@link #write} 是两者同源时的便捷组合。
 *
 * <p>失败处理分两层：写对象阶段出错立即删除已写的键；事务回滚则通过同步回调补删，
 * 避免"行没提交、对象留下"的孤儿。两处都只是尽力而为，删不掉时记 warn 交存储侧过期规则。
 */
@Service
public class PluginVersionArtifactWriter {

    private static final Logger log = LoggerFactory.getLogger(PluginVersionArtifactWriter.class);

    /** 源码写入结果：逐文件行数与未压缩总字节（审核页展示「源码 N 个文件 / M MB」）。 */
    /**
     * 写源码的结果。
     *
     * @param fingerprint 内容指纹（{@code path:sha256} 排序派生）；写行时已经算过每个文件的
     *                    sha256，顺带派生一次不增加任何 I/O。它进 {@code source_payload.build}，
     *                    用来回答「这份产物是哪份源码构建的」——重新构建同一份源码时指纹不变
     * @param lockfile    源码树里检出的 lockfile 名；没有则为 {@code null}
     * @param lockfileSha256 lockfile 的内容 sha256；仅用于事后对账，不参与任何判定
     */
    public record WrittenSource(int fileCount, long totalSize, String fingerprint,
                                String lockfile, String lockfileSha256) {
    }

    /**
     * 非构建路径的写入结果：同一份字节既是源码也是产物，两种视图的数都在这里。
     *
     * <p>保留这个聚合结果，是为了让 {@code NO_BUILD} 的受理链路一行都不用改——
     * 它拿到的字段名、语义与改造前完全相同。
     */
    public record Written(String tarballKey,
                          String sha512,
                          long tarballSizeBytes,
                          int fileCount,
                          long totalSize) {
    }

    /**
     * 产物写入结果：只含整包的信息。
     *
     * <p>{@code fileCount}/{@code totalSize} 不在这里——产物没有逐文件行，这两个数由调用方
     * 在规范化时从内存 entries 数出来后写进版本行，语义仍是「用户装到本地的东西」。
     */
    public record WrittenArtifact(String tarballKey, String sha512, long tarballSizeBytes) {
    }

    /** 与 {@code PluginBuildDecision} 判据同源：这几种文件名才代表「这是一棵源码树」。 */
    private static final java.util.Set<String> LOCKFILES = java.util.Set.of(
            "bun.lock", "bun.lockb", "package-lock.json", "pnpm-lock.yaml", "yarn.lock");

    private final ObjectStorageService objectStorage;
    private final PluginFileRepository files;

    public PluginVersionArtifactWriter(ObjectStorageService objectStorage, PluginFileRepository files) {
        this.objectStorage = Objects.requireNonNull(objectStorage);
        this.files = Objects.requireNonNull(files);
    }

    /**
     * 非构建路径的便捷写法：同一份字节既是源码也是产物。
     *
     * <p>{@code NO_BUILD} 的受理链路走这里，行为与改造前逐字节一致：整包先落、逐文件后落、
     * 最后一次性登记行。
     *
     * <p>逐文件写失败时要把<b>已经落下的整包</b>一起删掉。拆成两段之后各自的
     * {@code uploaded} 只覆盖自己写的键，事务外失败没有任何回滚钩子——少了这一步，
     * 「对象存储写了一半」就只剩一半清理，留下一个没人引用的整包。
     */
    public Written write(Long pluginId, Long versionId, byte[] tarball, List<PackageEntry> entries) {
        WrittenArtifact artifact = writeArtifact(pluginId, versionId, tarball);
        WrittenSource source;
        try {
            source = writeSource(pluginId, versionId, entries);
        } catch (RuntimeException failure) {
            deleteQuietly(List.of(artifact.tarballKey()));
            throw failure;
        }
        return new Written(artifact.tarballKey(), artifact.sha512(), artifact.tarballSizeBytes(),
                source.fileCount(), source.totalSize());
    }

    /**
     * 写产物整包：只落一个对象，<b>不产生任何 {@code plugin_file} 行</b>。
     *
     * @param tarball 已规范化的构建产物字节；键由 {@code pluginId} 与 {@code versionId} 派生
     */
    public WrittenArtifact writeArtifact(Long pluginId, Long versionId, byte[] tarball) {
        Objects.requireNonNull(pluginId, "pluginId");
        Objects.requireNonNull(versionId, "versionId");
        Objects.requireNonNull(tarball, "tarball");

        String tarballKey = PluginMarketContract.tarballObjectKey(pluginId, versionId);
        List<String> uploaded = new ArrayList<>(1);
        try {
            upload(tarballKey, tarball, "application/gzip");
            uploaded.add(tarballKey);
            registerRollbackCleanup(uploaded);
            return new WrittenArtifact(tarballKey, NpmTarballNormalizer.sha512Hex(tarball), tarball.length);
        } catch (RuntimeException failure) {
            deleteQuietly(uploaded);
            throw failure;
        }
    }

    /**
     * 写源码：逐文件一个对象 + 每个文件一行 {@code plugin_file}。
     *
     * <p>行里记的是「作者提交的字节」，不是发布包成员——构建路径下列出来的是源码树，
     * 这是审核能看见真实代码的前提（见 {@code docs/06-api-design.md} 的文件浏览语义）。
     */
    public WrittenSource writeSource(Long pluginId, Long versionId, List<PackageEntry> entries) {
        Objects.requireNonNull(pluginId, "pluginId");
        Objects.requireNonNull(versionId, "versionId");
        Objects.requireNonNull(entries, "entries");

        List<String> uploaded = new ArrayList<>(entries.size());
        List<PluginFile> rows = new ArrayList<>(entries.size());
        long totalSize = 0L;
        try {
            for (PackageEntry file : entries) {
                String storageKey = PluginMarketContract.fileObjectKey(pluginId, versionId, file.path());
                String contentType = file.contentType();
                byte[] content = file.content();
                upload(storageKey, content, contentType);
                uploaded.add(storageKey);
                rows.add(new PluginFile(versionId, file.path(), (long) content.length, contentType,
                        sha256Hex(content), storageKey));
                totalSize += content.length;
            }
            files.saveAll(rows);
            registerRollbackCleanup(uploaded);
            String lockfile = findLockfile(entries);
            return new WrittenSource(rows.size(), totalSize,
                    com.scb.dshhub.domain.shared.PackageContentFingerprint.compute(rows.stream()
                            .map(row -> new com.scb.dshhub.domain.shared.PackageContentFingerprint.FileHash(
                                    row.getFilePath(), row.getSha256()))
                            .toList()),
                    lockfile, lockfile == null ? null : sha256OfLockfile(entries, lockfile));
        } catch (RuntimeException failure) {
            deleteQuietly(uploaded);
            throw failure;
        }
    }

    /** 源码树里的 lockfile：只认包根，子目录里的嵌套 lockfile 不是「这是一棵源码树」的证据。 */
    private static String findLockfile(List<PackageEntry> entries) {
        for (PackageEntry entry : entries) {
            String path = entry.path();
            String name = path.indexOf('/') < 0 ? path : path.substring(path.lastIndexOf('/') + 1);
            if (path.indexOf('/') < 0 && LOCKFILES.contains(name)) {
                return name;
            }
        }
        return null;
    }

    private static String sha256OfLockfile(List<PackageEntry> entries, String lockfileName) {
        for (PackageEntry entry : entries) {
            if (lockfileName.equals(entry.path())) {
                return sha256Hex(entry.content());
            }
        }
        return null;
    }

    private void upload(String key, byte[] bytes, String contentType) {
        String effective = contentType == null ? "application/octet-stream" : contentType;
        objectStorage.putObject(key, new ByteArrayInputStream(bytes), bytes.length, effective);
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
