package com.scb.dshhub.task.plugin;

import com.scb.dshhub.config.PluginBuildProperties;
import com.scb.dshhub.config.PluginBuildSchedulingConfig;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.build.PluginBuildException;
import com.scb.dshhub.domain.plugin.build.PluginBuildTask;
import com.scb.dshhub.domain.plugin.build.PluginBuilder;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitPayload;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import com.scb.dshhub.service.plugin.PluginVersionStateService;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 服务端构建的执行者：认领任务行，把源码交给 builder 容器，收回产物并按原链路走完尾段。
 *
 * <p>与 {@code PluginPublicationWorker} 同形（认领 → 事务外外部调用 → 短事务落库），
 * 差别只在外部调用的时长与产物要再校验一遍：
 *
 * <pre>
 * 取源码对象 → 调 builder（HTTP） → 解析 / 归一化 / 校验产物 → Tx2 写制品 → Tx3 尾段
 * </pre>
 *
 * <p><b>构建成功不等于能发布</b>：产物还要过归档上限、清单解析、{@code name@version} 一致性
 * 与完整内容校验（含入口检查）。构建脚本改写了包名、或构建配错没产出 {@code lib/index.js}，
 * 都必须在这里拦住，不能交给扫描去发现。
 *
 * <p><b>无条件注册</b>：这里曾经挂着 {@code @ConditionalOnProperty(dshhub.plugin.build.enabled)}，
 * 与判定层的开关同生共死。开关删除后如果留着这行注解，worker 会永远不启动——判定照常把源码包
 * 受理成 {@code BUILDING}，却没有任何人去认领任务，版本就永久停在「构建中」。
 * builder 不可用由任务侧的退避与 {@code BUILD_FAILED} 表达，注册本身不该有条件。
 */
@Component
public class PluginBuildWorker {

    private static final Logger log = LoggerFactory.getLogger(PluginBuildWorker.class);

    private final PluginVersionStateService state;
    private final PluginBuilder builder;
    private final ObjectStorageService objectStorage;
    private final TarGzPackageReader tarballReader;
    private final NpmTarballNormalizer tarballNormalizer;
    private final PluginMetadataParser metadataParser;
    private final PluginPackageValidator validator;
    private final ArchiveLimits archiveLimits;
    private final SecurityScanService securityScanService;
    private final PluginBuildProperties properties;
    /** 扫描开关与 {@code SecurityScanService} 同源；关闭时尾段不触发扫描，与受理链路一致。 */
    private final boolean scanEnabledForBuild;
    private final String owner = PluginWorkerIdentity.ownerId();

    public PluginBuildWorker(PluginVersionStateService state,
                             PluginBuilder builder,
                             ObjectStorageService objectStorage,
                             TarGzPackageReader tarballReader,
                             NpmTarballNormalizer tarballNormalizer,
                             PluginMetadataParser metadataParser,
                             PluginPackageValidator validator,
                             ArchiveLimits archiveLimits,
                             SecurityScanService securityScanService,
                             PluginBuildProperties properties,
                             @Value("${dshhub.security.scanner.enabled:false}") boolean scanEnabled) {
        this.state = state;
        this.builder = builder;
        this.objectStorage = objectStorage;
        this.tarballReader = tarballReader;
        this.tarballNormalizer = tarballNormalizer;
        this.metadataParser = metadataParser;
        this.validator = validator;
        this.archiveLimits = archiveLimits;
        this.securityScanService = securityScanService;
        this.properties = properties;
        this.scanEnabledForBuild = scanEnabled;
    }

    @Scheduled(fixedDelayString = "${dshhub.plugin.build.interval-ms:5000}",
            scheduler = PluginBuildSchedulingConfig.SCHEDULER_BEAN_NAME)
    public void dispatchBuildTasks() {
        List<PluginBuildTask> claimed;
        try {
            claimed = state.claimBuildTasks(owner, properties.getBatchSize(), properties.getLease());
        } catch (RuntimeException failure) {
            log.warn("Failed to claim plugin build tasks: {}", failure.getClass().getSimpleName());
            return;
        }
        for (PluginBuildTask task : claimed) {
            try {
                build(task, state.loadBuildVersion(task.getPluginVersionId()));
            } catch (RuntimeException failure) {
                // 认领只是租约：真正的失败分类在 build 内部落库，这里兜住锁冲突之类的意外。
                log.warn("Plugin build task will be recovered: versionId={}, errorType={}",
                        task.getPluginVersionId(), failure.getClass().getSimpleName());
            }
        }
    }

    void build(PluginBuildTask task, PluginVersion version) {
        Long versionId = version.getId();

        // 可恢复点：产物已落库说明构建那一步完成了，重入只需重做尾段（幂等）。
        if (version.getTarballKey() == null) {
            String packageName = packageNameOf(version);
            if (packageName.isBlank()) {
                // 载荷里没有包名：既盖不出构建请求，也没法核对产物坐标，只能让作者重传。
                state.failBuildTask(versionId, owner,
                        "This submission does not record a package name, so it cannot be built. Resubmit the package.");
                return;
            }
            PluginBuilder.BuildResult result;
            try {
                result = builder.build(new PluginBuilder.BuildRequest(versionId, packageName,
                        version.getVersion(), sourceTarball(version)));
            } catch (PluginBuildException failure) {
                if (failure.isRetryable()) {
                    retryOrFail(task, failure.code(), failure.reason());
                } else {
                    state.failBuildTask(versionId, owner, failure.reason());
                }
                return;
            } catch (RuntimeException failure) {
                retryOrFail(task, "internal", "the build failed with an unexpected error; retry shortly");
                return;
            }
            applyArtifact(task, version, packageName, result);
        }

        PluginVersion built = state.loadBuildVersion(versionId);
        state.applyBuildTail(versionId);
        triggerScan(built);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("version", built.getVersion());
        Map<String, Object> buildInfo = buildInfoOf(built);
        detail.put("packageManager", buildInfo.getOrDefault("packageManager", ""));
        detail.put("durationMs", buildInfo.getOrDefault("durationMs", 0));
        detail.put("artifactSha512", built.getSha512() == null ? "" : built.getSha512());
        detail.put("fileCount", built.getFileCount());
        state.completeBuildTask(versionId, owner, detail);
    }

    /** 产物落库（Tx2）：解析 → 归一化 → 校验，任何一步不过都是终态。 */
    private void applyArtifact(PluginBuildTask task, PluginVersion version, String packageName,
                               PluginBuilder.BuildResult result) {
        Long versionId = version.getId();
        NpmTarballNormalizer.NormalizedTarball normalized;
        List<PackageEntry> entries;
        try {
            entries = tarballReader.read(new ByteArrayInputStream(result.tarball()), archiveLimits);
            PluginMetadata metadata = parseManifest(entries);
            requireSameCoordinates(version, packageName, metadata);
            validator.requireValid(entries, metadata);
            normalized = tarballNormalizer.normalize(entries);
        } catch (LocalizedDomainException rejected) {
            // 归档超限 / 清单不可解析 / 内容不合规 / 包名版本不一致：重跑不会有别的结果。
            String reason = sentenceOf(rejected);
            state.failBuildTask(versionId, owner, reason);
            return;
        } catch (RuntimeException unexpected) {
            retryOrFail(task, "pack_failed", "the built package could not be read; retry shortly");
            return;
        }
        try {
            // 构建的可观测信息与产物同一次写入：两者拆开事务时，后者失败会永久缺一条记录。
            Map<String, Object> buildInfo = new LinkedHashMap<>();
            buildInfo.put("packageManager", result.packageManager());
            buildInfo.put("durationMs", result.durationMs());
            buildInfo.put("artifactSha512", normalized.sha512());
            buildInfo.put("artifactFileCount", normalized.entryCount());
            buildInfo.put("attempt", task.getAttemptCount());
            buildInfo.put("finishedAt", Instant.now().toString());
            state.applyBuiltArtifact(versionId, normalized.bytes(),
                    normalized.entryCount(), normalized.uncompressedBytes(), buildInfo);
        } catch (RuntimeException persistFailure) {
            // 写对象/写库失败可能只是抖动；重入时 tarballKey 为空会重新构建，幂等。
            retryOrFail(task, "internal", "the built package could not be stored; retry shortly");
        }
    }

    private void triggerScan(PluginVersion version) {
        if (!scanEnabledForBuild || version.getTarballKey() == null) {
            return;
        }
        Map<String, String> options = new LinkedHashMap<>();
        options.put("packageName", packageNameOf(version));
        options.put("version", version.getVersion());
        options.put("spec", packageNameOf(version) + "@" + version.getVersion());
        securityScanService.triggerScan(version.getId(), version.getTarballKey(),
                version.getCreatedBy(), options);
    }

    /**
     * 可重试失败的统一落点：未到上限就按 {@code attempts × backoff} 退避，已到上限落终态。
     *
     * <p>退避期间版本仍是 {@code BUILDING}——界面显示「构建中」比「失败→构建中」反复闪要诚实。
     */
    private void retryOrFail(PluginBuildTask task, String code, String reason) {
        int attempts = task.getAttemptCount();
        if (attempts >= properties.getMaxAttempts()) {
            state.failBuildTask(task.getPluginVersionId(), owner, reason);
            log.warn("Plugin build retries exhausted: versionId={}, attempt={}, code={}",
                    task.getPluginVersionId(), attempts, code);
            return;
        }
        Duration backoff = properties.getRetryBackoff().multipliedBy(attempts);
        Instant nextAttemptAt = Instant.now().plus(backoff);
        state.retryBuildTask(task.getPluginVersionId(), owner, reason, nextAttemptAt);
    }

    private byte[] sourceTarball(PluginVersion version) {
        String key = PluginMarketContract.sourceObjectKey(version.getId());
        try (InputStream stream = objectStorage.getObject(key)) {
            return stream.readAllBytes();
        } catch (IOException | RuntimeException failure) {
            // 源码快照丢了：不可自动修复，让作者重传（build 失败原因说清这一点）。
            throw PluginBuildException.terminal("source_missing",
                    "The source snapshot for this version is no longer available. Resubmit the package.");
        }
    }

    private PluginMetadata parseManifest(List<PackageEntry> entries) {
        PackageEntry manifest = PackageEntries.findRootFile(entries, "package.json").orElseThrow(
                () -> PluginBuildException.terminal("pack_failed",
                        "The built package has no package.json at its root. Fix the package's files field."));
        return metadataParser.parse(manifest.content());
    }

    /**
     * 构建脚本可以改写清单：改出来的包名/版本与受理坐标不一致时不能发。
     *
     * <p>包名尤其要卡：代发时 {@code materializeForPublication} 与索引都按包名取对象键，
     * 让一个被改名的产物上线，等于把一个包塞进另一条路径。
     */
    private static void requireSameCoordinates(PluginVersion version, String expectedPackageName,
                                               PluginMetadata metadata) {
        if (!expectedPackageName.equals(metadata.name())) {
            throw PluginBuildException.terminal("coordinates_changed",
                    "The built package is named " + metadata.name() + " but this submission is "
                            + expectedPackageName + ". Fix the build so it keeps the manifest name.");
        }
        if (!version.getVersion().equals(metadata.version())) {
            throw PluginBuildException.terminal("coordinates_changed",
                    "The built package declares version " + metadata.version()
                            + " but this submission is " + version.getVersion()
                            + ". Fix the build so it keeps the manifest version.");
        }
    }

    private static String sentenceOf(LocalizedDomainException rejected) {
        Object[] args = rejected.messageArgs();
        String detail = args.length == 0 ? rejected.errorCode() : String.valueOf(args[0]);
        return "Plugin build failed: the built package is not publishable — " + detail
                + ". Fix the package and resubmit it.";
    }

    /** 受理时冻结的包名：构建分支写在 {@code source_payload.build}，npm 来源在载荷顶层。 */
    private static String packageNameOf(PluginVersion version) {
        Map<String, Object> payload = version.getSourcePayload();
        Object value = PluginSubmitPayload.build(payload).get(PluginSubmitPayload.PACKAGE_NAME);
        if (value == null && payload != null) {
            value = payload.get(PluginSubmitPayload.PACKAGE_NAME);
        }
        return value == null ? "" : String.valueOf(value);
    }

    private static Map<String, Object> buildInfoOf(PluginVersion version) {
        return PluginSubmitPayload.build(version.getSourcePayload());
    }
}
