package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.PackageArchive;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 包入口：把「一次上传或一次仓库地址」解析成可发布的内容。
 *
 * <p>这是<b>纯解析</b>，不写任何对象、不写任何表。预检页调它拿坐标与提示，
 * 发布受理再调它一次拿同一份字节——两次的结果由包的字节本身保证一致，
 * 服务端不保存中间物，"预检留下的东西"这个状态因此不存在。
 *
 * <p>两条来源的差异只到「怎么拿到字节」为止：zip 走 {@link SafeZipExtractor}，
 * git 走 {@link PluginGitPreviewSource}（检查 + 浅克隆）。此后同一条路径：
 * 规范化 tarball → sha512 → 返回内容清单。
 */
@Service
public class PluginPackageIntakeService {

    /** 上传包上限 50 MiB（design §14 / PRD §6.2）。 */
    public static final long MAX_UPLOAD_BYTES = 50L * 1024L * 1024L;

    /** 需要用户确认的条目数阈值：超过它意味着包内文件树不再「一眼能看完」。 */
    static final int WARN_ENTRY_COUNT = 2000;

    /** 需要用户确认的未压缩体积阈值。 */
    static final long WARN_UNCOMPRESSED_BYTES = 50L * 1024L * 1024L;

    static final String WARN_ENTRY_COUNT_LARGE = "ENTRY_COUNT_LARGE";
    static final String WARN_UNCOMPRESSED_LARGE = "UNCOMPRESSED_LARGE";

    /**
     * 一次解析的结果。
     *
     * <p>{@code tarball} 是规范化后的整包字节，{@code archive} 是同一份内容的逐文件视图——
     * 两者来自同一次解包，不存在"包与清单不一致"的窗口。
     */
    public record Prepared(PluginSubmitSource source,
                           String packageName,
                           String version,
                           byte[] tarball,
                           String sha512,
                           PackageArchive archive,
                           List<String> warnings,
                           String repositoryUrl,
                           String gitBranch,
                           String gitCommit,
                           Instant gitResolvedAt,
                           String readme,
                           Presentation presentation) {

        public int entryCount() {
            return archive.fileCount();
        }

        public long uncompressedBytes() {
            return archive.totalBytes();
        }
    }

    /** 包内自带的展示信息，供发布页预填；三项都可能为 {@code null}。 */
    public record Presentation(String displayName, String shortDescription, String overview) {
    }

    private final NpmRegistryPort npmRegistry;
    private final SafeZipExtractor zipExtractor;
    private final NpmTarballNormalizer tarballNormalizer;
    private final PluginMetadataParser metadataParser;
    private final PluginPackageInspector packageInspector;
    private final ArchiveLimits archiveLimits;
    private final PluginGitPreviewSource gitPreviewSource;
    private final PluginIconPrecheck iconPrecheck;
    private final GitSourceConfig gitConfig;

    /**
     * 发布通道是否要求私服可用，<b>与来源无关</b>。
     *
     * <p>zip 与 git 都由 {@code PluginPublicationWorker} 代发到私服，代发失败统一落
     * {@code PUBLISH_FAILED} 并由重试服务兜底。因此「私服不可用」是两条入口的共同前置条件：
     * 只对 zip 拦、对 git 放行，会让同一件事在两条入口上得到不同结论。
     */
    private final boolean requireRegistry;

    public PluginPackageIntakeService(@Qualifier("npmRegistryHttpAdapter") NpmRegistryPort npmRegistry,
                                      SafeZipExtractor zipExtractor,
                                      NpmTarballNormalizer tarballNormalizer,
                                      PluginMetadataParser metadataParser,
                                      PluginPackageInspector packageInspector,
                                      ArchiveLimits archiveLimits,
                                      PluginGitPreviewSource gitPreviewSource,
                                      PluginIconPrecheck iconPrecheck,
                                      GitSourceConfig gitConfig,
                                      @Value("${dshhub.plugin.preview.require-registry:"
                                              + "${dshhub.plugin.upload.require-registry:true}}")
                                      boolean requireRegistry) {
        this.npmRegistry = Objects.requireNonNull(npmRegistry);
        this.zipExtractor = Objects.requireNonNull(zipExtractor);
        this.tarballNormalizer = Objects.requireNonNull(tarballNormalizer);
        this.metadataParser = Objects.requireNonNull(metadataParser);
        this.packageInspector = Objects.requireNonNull(packageInspector);
        this.archiveLimits = Objects.requireNonNull(archiveLimits);
        this.gitPreviewSource = Objects.requireNonNull(gitPreviewSource);
        this.iconPrecheck = Objects.requireNonNull(iconPrecheck);
        this.gitConfig = gitConfig == null ? GitSourceConfig.disabled() : gitConfig;
        this.requireRegistry = requireRegistry;
    }

    /**
     * 解析一次来源。
     *
     * <p><b>不开事务</b>：git 侧要跑一次浅克隆（预算 60s），关进事务等于让数据库连接陪等。
     * <b>不校验空间权限</b>：解析不产生任何空间内可见的东西，写权限由受理把守。
     */
    public Prepared prepare(PluginPackageCommand command) {
        Objects.requireNonNull(command, "command");
        if (command.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        requirePublishChannel();
        return command.isGit() ? prepareGit(command) : prepareZip(command);
    }

    /**
     * 私服不可用时的统一 503。
     *
     * <p>放在来源分派之前：zip 与 git 由同一个代发通道上架，闸门也必须对两者同时生效。
     */
    private void requirePublishChannel() {
        if (requireRegistry && !npmRegistry.supportsPublication()) {
            throw new DomainUnavailableException("plugin.error.uploadSourceDisabled",
                    "PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED", Map.of());
        }
    }

    private Prepared prepareZip(PluginPackageCommand command) {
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
                        Map.of("sourceType", PluginSubmitSource.ZIP.dbValue())));
        // 上传卡片上写的就是「ZIP 根目录需包含 package.json、cordis.patch.yml」，
        // 所以这里必须真的拦：缺补丁清单的包装到 DSH 上不会生效。
        packageInspector.requireBundlePatch(
                archive.findRootFile(PluginPackageInspector.BUNDLE_PATCH_FILE).isPresent());
        PluginMetadata metadata = metadataParser.parse(packageJson.bytes());
        // 图标：与 git 侧共用同一条规则，同一个包换入口不会得到不同结论。
        iconPrecheck.requireValid(archive, metadata);
        String readme = readmeOf(archive);
        PluginMetadata presented = metadata.withBody(readme);
        NpmTarballNormalizer.NormalizedTarball normalized = tarballNormalizer.normalize(archive);
        return new Prepared(PluginSubmitSource.ZIP, metadata.name(), metadata.version(),
                normalized.bytes(), normalized.sha512(), archive,
                warningsFor(normalized.entryCount(), normalized.uncompressedBytes()),
                null, null, null, null, readme, presentationOf(presented));
    }

    private Prepared prepareGit(PluginPackageCommand command) {
        GitCloneUrl url = GitCloneUrl.parse(command.gitUrl(), gitConfig);
        PluginGitPreviewSource.Result result = gitPreviewSource.preview(url);
        return new Prepared(PluginSubmitSource.GIT, result.packageName(), result.version(),
                result.tarball(), result.sha512(), result.archive(),
                warningsFor(result.entryCount(), result.uncompressedBytes()),
                url.canonicalUrl(), result.ref().branch(), result.ref().commit(),
                result.ref().resolvedAt(), readmeOf(result.archive()),
                new Presentation(result.displayName(), result.shortDescription(), result.overview()));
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
    private Presentation presentationOf(PluginMetadata metadata) {
        String overview = metadata.overview();
        if (overview != null && overview.length() > PluginMetadata.MAX_OVERVIEW_LENGTH) {
            overview = overview.substring(0, PluginMetadata.MAX_OVERVIEW_LENGTH);
        }
        return new Presentation(metadata.displayName(), metadata.shortDescription(), overview);
    }

    /**
     * 需要用户确认的提示集合，来源无关（zip / git 产生同一套判定）。
     *
     * <p>顺序固定：前端按顺序渲染确认清单，顺序漂移会让同一个包两次解析的清单长得不一样。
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
