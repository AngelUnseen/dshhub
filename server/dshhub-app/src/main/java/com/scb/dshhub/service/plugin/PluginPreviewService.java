package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.preview.PluginPreview;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewConfig;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewMetadata;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewRepository;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewSourceType;
import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.dto.PluginPreviewResponse;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.PackageArchive;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 预检：把「一次上传或一次仓库地址」变成一个可以被受理的冻结制品。
 *
 * <p>这一步只回答三个问题：<b>包坐标是什么、字节指纹是什么、字节放在哪</b>。
 * 它不做包名占用检查、不做 {@code name@version} 冲突检查、不建插件也不建版本——
 * 那些是 publish 的事。这个分界让 preview 可以完全幂等于「解包 + 落对象 + 插一行」，
 * 重传同一个包只会多一条预检行，不会碰到业务数据。
 *
 * <p>两条来源的差异只到「怎么拿到字节」为止：zip 走 {@link SafeZipExtractor}，
 * git 走 {@link PluginGitPreviewSource}（检查 + 浅克隆）。此后是同一条路径：
 * 规范化 tarball → sha512 → 落对象 → 插 {@code plugin_preview}。
 *
 * <p><b>不写审计</b>：预检不是业务事件，落审计只会把每次「传错了重传」都写进治理证据里。
 * 真正的受理事件由 publish 记录。
 */
@Service
public class PluginPreviewService {

    private static final Logger log = LoggerFactory.getLogger(PluginPreviewService.class);

    /** 上传包上限 50 MiB（design §14 / PRD §6.2）。 */
    public static final long MAX_UPLOAD_BYTES = 50L * 1024L * 1024L;

    /** 需要用户确认的条目数阈值：超过它意味着包内文件树不再「一眼能看完」。 */
    static final int WARN_ENTRY_COUNT = 2000;

    /** 需要用户确认的未压缩体积阈值。 */
    static final long WARN_UNCOMPRESSED_BYTES = 50L * 1024L * 1024L;

    static final String WARN_ENTRY_COUNT_LARGE = "ENTRY_COUNT_LARGE";
    static final String WARN_UNCOMPRESSED_LARGE = "UNCOMPRESSED_LARGE";

    private final PluginPreviewRepository previews;
    private final PluginPreviewCleanupService cleanupService;
    private final NpmRegistryPort npmRegistry;
    private final SafeZipExtractor zipExtractor;
    private final NpmTarballNormalizer tarballNormalizer;
    private final PluginMetadataParser metadataParser;
    private final PluginPackageInspector packageInspector;
    private final ArchiveLimits archiveLimits;
    private final PluginGitPreviewSource gitPreviewSource;
    private final GitSourceConfig gitConfig;
    private final PluginPreviewConfig previewConfig;
    private final ObjectStorageService objectStorage;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * 上传通道是否要求私服可用。
     *
     * <p>语义上 zip 与 git 完全对等：两者都要由 {@code PluginPublicationWorker} 代发到私服，
     * 代发失败统一落 {@code PUBLISH_FAILED} 并由重试服务兜底。因此「私服不可用」属于代发阶段的
     * 失败，不是预检的前提。生产保持 {@code true}（早失败、错误码明确），本地没有私服时置
     * {@code false}，否则整条上传链路会被一道与 git 不对等的闸门堵死。
     */
    private final boolean requireRegistryForUpload;

    public PluginPreviewService(PluginPreviewRepository previews,
                                PluginPreviewCleanupService cleanupService,
                                @Qualifier("npmRegistryHttpAdapter") NpmRegistryPort npmRegistry,
                                SafeZipExtractor zipExtractor,
                                NpmTarballNormalizer tarballNormalizer,
                                PluginMetadataParser metadataParser,
                                PluginPackageInspector packageInspector,
                                ArchiveLimits archiveLimits,
                                PluginGitPreviewSource gitPreviewSource,
                                GitSourceConfig gitConfig,
                                PluginPreviewConfig previewConfig,
                                ObjectStorageService objectStorage,
                                ObjectMapper objectMapper,
                                Clock clock,
                                @Value("${dshhub.plugin.upload.require-registry:true}")
                                boolean requireRegistryForUpload) {
        this.previews = Objects.requireNonNull(previews);
        this.cleanupService = Objects.requireNonNull(cleanupService);
        this.npmRegistry = Objects.requireNonNull(npmRegistry);
        this.zipExtractor = Objects.requireNonNull(zipExtractor);
        this.tarballNormalizer = Objects.requireNonNull(tarballNormalizer);
        this.metadataParser = Objects.requireNonNull(metadataParser);
        this.packageInspector = Objects.requireNonNull(packageInspector);
        this.archiveLimits = Objects.requireNonNull(archiveLimits);
        this.gitPreviewSource = Objects.requireNonNull(gitPreviewSource);
        this.gitConfig = gitConfig == null ? GitSourceConfig.disabled() : gitConfig;
        this.previewConfig = previewConfig == null ? PluginPreviewConfig.defaults() : previewConfig;
        this.objectStorage = Objects.requireNonNull(objectStorage);
        this.objectMapper = Objects.requireNonNull(objectMapper);
        this.clock = Objects.requireNonNull(clock);
        this.requireRegistryForUpload = requireRegistryForUpload;
    }

    /**
     * 执行一次预检。
     *
     * <p>方法本身<b>不开事务</b>：git 侧要跑一次浅克隆（预算 60s），把它关进事务等于
     * 让数据库连接陪着一路等。落对象与插行是两步本地操作，失败各自补偿。
     *
     * <p><b>不校验空间权限</b>：预检只产出制品，不产生任何空间内可见的东西；写权限由
     * publish 的 {@code requireWritableNamespace} 把守。这里只要求已登录（actor 非空）。
     */
    public PluginPreviewResponse preview(PluginPreviewCommand command, String actorId) {
        Objects.requireNonNull(command, "command");
        if (command.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        return switch (command.sourceType()) {
            case ZIP -> previewZip(command, actorId);
            case GIT -> previewGit(command, actorId);
        };
    }

    private PluginPreviewResponse previewZip(PluginPreviewCommand command, String actorId) {
        // 上传物最终要由平台代发到私服；私服不可用时上传通道整体不可用（错误码语义即「私服不可用」）。
        // 本地/离线环境通过 dshhub.plugin.upload.require-registry=false 关闭这道前置闸，
        // 把「私服不可用」留到代发阶段（与 git 来源一致）。
        if (requireRegistryForUpload && !npmRegistry.supportsPublication()) {
            throw new DomainUnavailableException("plugin.error.uploadSourceDisabled",
                    "PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED", Map.of());
        }
        byte[] uploaded = command.bytes();
        if (uploaded.length > MAX_UPLOAD_BYTES) {
            throw new DomainPayloadTooLargeException("plugin.error.archiveTooLarge",
                    "PLUGIN_ARCHIVE_TOO_LARGE",
                    Map.of("actualBytes", uploaded.length, "limitBytes", MAX_UPLOAD_BYTES));
        }
        PackageArchive archive = zipExtractor.extract(new ByteArrayInputStream(uploaded),
                archiveLimits, uploaded.length);
        PackageArchive.File packageJson = archive.findRootFile("package.json")
                .orElseThrow(() -> new DomainBadRequestException("plugin.error.invalidPackage",
                        "PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                        Map.of("sourceType", PluginPreviewSourceType.ZIP.dbValue())));
        // 上传卡片上写的就是「ZIP 根目录需包含 package.json、cordis.patch.yml」，
        // 所以这里必须真的拦：缺补丁清单的包装到 DSH 上不会生效。
        packageInspector.requireBundlePatch(archive.findRootFile(PluginPackageInspector.BUNDLE_PATCH_FILE).isPresent());
        PluginMetadata metadata = metadataParser.parse(packageJson.bytes());
        PluginMetadata presented = metadata.withBody(readmeOf(archive));
        NpmTarballNormalizer.NormalizedTarball normalized = tarballNormalizer.normalize(archive);
        return stage(PluginPreviewSourceType.ZIP, metadata.name(), metadata.version(),
                normalized.bytes(), normalized.sha512(), normalized.entryCount(),
                normalized.uncompressedBytes(), null, null, null,
                presentationOf(presented), actorId);
    }

    private PluginPreviewResponse previewGit(PluginPreviewCommand command, String actorId) {
        GitCloneUrl url = GitCloneUrl.parse(command.gitUrl(), gitConfig);
        PluginGitPreviewSource.Result result = gitPreviewSource.preview(url);
        if (!result.ok()) {
            // 检查报告：200 + ok=false，不写行、不落对象。
            return new PluginPreviewResponse(null, null, null, null,
                    PluginPreviewSourceType.GIT.dbValue(), 0, 0L, List.of(), false,
                    result.checks(), null, result.errorCode(), null);
        }
        PluginPreviewResponse.Resolved resolved =
                new PluginPreviewResponse.Resolved(result.ref().branch(), result.ref().commit());
        return stage(PluginPreviewSourceType.GIT, result.packageName(), result.version(),
                result.tarball(), result.sha512(), result.entryCount(), result.uncompressedBytes(),
                result.ref().branch(), result.ref().commit(), url.canonicalUrl(),
                new PluginPreviewResponse.Presentation(result.displayName(),
                        result.shortDescription(), result.overview()), actorId);
    }

    /**
     * 落对象 + 插行，两条来源共用的唯一写入点。
     *
     * <p>插行失败必须把刚写进去的对象删掉：否则每次「包名非法」的重传都会留下一个
     * 没有任何行引用的对象，而清理任务是按行扫的，永远扫不到它。
     */
    private PluginPreviewResponse stage(PluginPreviewSourceType sourceType,
                                        String packageName, String version, byte[] tarball,
                                        String sha512, int entryCount, long uncompressedBytes,
                                        String gitBranch, String gitCommit, String repositoryUrl,
                                        PluginPreviewResponse.Presentation presentation,
                                        String actorId) {
        String key = PluginMarketContract.previewObjectKey(UUID.randomUUID().toString());
        List<String> warnings = warningsFor(entryCount, uncompressedBytes);
        putObject(key, tarball);
        PluginPreview saved;
        try {
            Instant createdAt = Instant.now(clock);
            saved = previews.save(PluginPreview.newPreview(actorId, sourceType,
                    sha512, tarball.length, packageName, version, key, gitBranch, gitCommit,
                    serializeMetadata(entryCount, uncompressedBytes, warnings, repositoryUrl,
                            presentation == null ? null : presentation.displayName(),
                            presentation == null ? null : presentation.shortDescription()),
                    createdAt, createdAt.plus(previewConfig.ttlFor(sourceType))));
        } catch (RuntimeException e) {
            deleteOrphan(key);
            throw e;
        }
        log.info("Plugin preview staged: previewId={}, sourceType={}, entries={}, bytes={}",
                saved.getId(), sourceType.dbValue(), entryCount, tarball.length);
        return new PluginPreviewResponse(saved.getTarballKey(), saved.getSha512(),
                saved.getPackageName(), saved.getVersion(), sourceType.dbValue(), entryCount,
                uncompressedBytes, warnings, true, Map.of(),
                gitBranch == null ? null : new PluginPreviewResponse.Resolved(gitBranch, gitCommit),
                null, presentation);
    }

    /**
     * 包内正文：README 是插件的「详细概览」兜底来源，与技能侧读 {@code SKILL.md} 同角色。
     *
     * <p>与物化阶段共用同一份截断上限（{@link PluginPackageInspector#MAX_README_CHARS}），
     * 保证预检看到的正文与上架后详情页展示的是同一段文字。
     */
    private String readmeOf(PackageArchive archive) {
        return archive.findReadme()
                .map(file -> new String(file.bytes(), StandardCharsets.UTF_8))
                .map(raw -> raw.length() <= PluginPackageInspector.MAX_README_CHARS
                        ? raw : raw.substring(0, PluginPackageInspector.MAX_README_CHARS))
                .orElse(null);
    }

    /**
     * 把包内元数据压成发布页要预填的三项。
     *
     * <p>{@code overview} 单独截到 {@link PluginMetadata#MAX_OVERVIEW_LENGTH}：README 允许 10 万字符，
     * 而概览编辑器只接受 2 万，直接透传会让用户点开编辑器就撞校验。
     */
    private PluginPreviewResponse.Presentation presentationOf(PluginMetadata metadata) {
        String overview = metadata.overview();
        if (overview != null && overview.length() > PluginMetadata.MAX_OVERVIEW_LENGTH) {
            overview = overview.substring(0, PluginMetadata.MAX_OVERVIEW_LENGTH);
        }
        return new PluginPreviewResponse.Presentation(metadata.displayName(),
                metadata.shortDescription(), overview);
    }

    /** 统计与提示一起冻结进行内：publish 不再重算，也就不会因为阈值调整而"凭空多出提示"。 */
    private String serializeMetadata(int entryCount, long uncompressedBytes, List<String> warnings,
                                     String repositoryUrl, String displayName,
                                     String shortDescription) {
        try {
            return objectMapper.writeValueAsString(new PluginPreviewMetadata(entryCount,
                    uncompressedBytes, warnings, repositoryUrl, displayName, shortDescription));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize plugin preview metadata", e);
        }
    }

    private void putObject(String key, byte[] bytes) {
        objectStorage.putObject(key, new ByteArrayInputStream(bytes), bytes.length,
                "application/gzip");
    }

    private void deleteOrphan(String key) {
        try {
            objectStorage.deleteObject(key);
        } catch (RuntimeException e) {
            // 行没写成，对象成了孤儿：清理任务按行扫描，永远扫不到它。
            // 记 warn 交对象存储侧的过期规则兜底，不阻断请求。
            log.warn("Failed to delete orphaned plugin preview object after a failed insert");
        }
    }

    /**
     * 撤销一次预检：只做键形态校验，归属与引用判定在清理服务里（那里才有删除与补偿）。
     *
     * @throws com.scb.dshhub.domain.shared.exception.DomainBadRequestException 键形态非法
     */
    public void revoke(String fileId, String actorId) {
        if (fileId == null || !PluginMarketContract.isPreviewObjectKey(fileId)) {
            throw new DomainBadRequestException("plugin.error.previewKeyInvalid",
                    "PLUGIN_PREVIEW_KEY_INVALID", Map.of("field", "fileId"));
        }
        cleanupService.revoke(fileId, actorId);
    }

    /**
     * 需要用户确认的提示集合，来源无关（zip / git 产生同一套判定）。
     *
     * <p>顺序固定：前端按顺序渲染确认清单，顺序漂移会让同一个包两次预览的清单长得不一样。
     */
    static List<String> warningsFor(int entryCount, long uncompressedBytes) {
        List<String> warnings = new ArrayList<>(2);
        if (entryCount > WARN_ENTRY_COUNT) {
            warnings.add(WARN_ENTRY_COUNT_LARGE);
        }
        if (uncompressedBytes > WARN_UNCOMPRESSED_BYTES) {
            warnings.add(WARN_UNCOMPRESSED_LARGE);
        }
        return List.copyOf(warnings);
    }
}
