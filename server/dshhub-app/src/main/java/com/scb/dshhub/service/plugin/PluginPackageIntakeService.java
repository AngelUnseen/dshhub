package com.scb.dshhub.service.plugin;

import com.scb.dshhub.controller.support.PluginPackageArchiveExtractor;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 包入口：把「一次上传、一次仓库地址或一份已存在的文件清单」解析成可发布的内容。
 *
 * <p>这是<b>纯解析</b>，不写任何对象、不写任何表。预检页调它拿坐标与提示，
 * 发布受理再调它一次拿同一份字节——两次的结果由包的字节本身保证一致，
 * 服务端不保存中间物，"预检留下的东西"这个状态因此不存在。
 *
 * <p>三条入口的差异只到「怎么拿到字节」为止：取包由
 * {@link PluginPackageArchiveExtractor} 负责（zip 安全解包 / git 检查 + 浅克隆），
 * 重发由 {@code PluginRereleaseAppService} 逐文件读回已有版本。此后同一条路径：
 * 解析清单 → 规范化 tarball → sha512 → 返回内容清单，与技能侧
 * {@code SkillPublishService#publishFromEntries} 同构。
 */
@Service
public class PluginPackageIntakeService {

    /** 需要用户确认的条目数阈值：超过它意味着包内文件树不再「一眼能看完」。 */
    static final int WARN_ENTRY_COUNT = 2000;

    /** 需要用户确认的未压缩体积阈值。 */
    static final long WARN_UNCOMPRESSED_BYTES = 50L * 1024L * 1024L;

    static final String WARN_ENTRY_COUNT_LARGE = "ENTRY_COUNT_LARGE";
    static final String WARN_UNCOMPRESSED_LARGE = "UNCOMPRESSED_LARGE";

    static final String PACKAGE_JSON = "package.json";

    /**
     * 一次解析的结果。
     *
     * <p>{@code tarball} 是规范化后的整包字节，{@code entries} 是同一份内容的逐文件视图——
     * 两者来自同一次解包，不存在"包与清单不一致"的窗口。
     *
     * <p>{@code source} 是「这次字节怎么来的」（决定 source_payload 写 zip 还是 git），
     * {@code submissionSource} 是「这个版本最初从哪来」：首次受理两者相同，重发时后者继承
     * 源版本、前者恒为 ZIP（制品已在本站，走代发通道）。
     */
    public record Prepared(PluginSubmitSource source,
                           PluginSubmitSource submissionSource,
                           String packageName,
                           String version,
                           byte[] tarball,
                           String sha512,
                           List<PackageEntry> entries,
                           List<String> warnings,
                           String repositoryUrl,
                           String gitBranch,
                           String gitCommit,
                           Instant gitResolvedAt,
                           String readme,
                           Presentation presentation,
                           PluginMetadata metadata) {

        public int entryCount() {
            return PackageEntries.fileCount(entries);
        }

        public long uncompressedBytes() {
            return PackageEntries.totalBytes(entries);
        }
    }

    /** 包内自带的展示信息，供发布页预填；三项都可能为 {@code null}。 */
    public record Presentation(String displayName, String shortDescription, String overview) {
    }

    private final NpmRegistryPort npmRegistry;
    private final PluginPackageArchiveExtractor archiveExtractor;
    private final NpmTarballNormalizer tarballNormalizer;
    private final PluginMetadataParser metadataParser;
    private final PluginIconPrecheck iconPrecheck;
    /** 构建开关与源码上限：只有开启服务端构建时才按更宽的一套判源码树。 */
    private final com.scb.dshhub.config.PluginBuildProperties buildProperties;
    private final com.scb.dshhub.domain.plugin.validation.ArchiveLimits archiveLimits;

    /**
     * 发布通道是否要求私服可用，<b>与来源无关</b>。
     *
     * <p>zip 与 git 都由 {@code PluginPublicationWorker} 代发到私服，代发失败统一落
     * {@code PUBLISH_FAILED} 并由重试服务兜底。因此「私服不可用」是两条入口的共同前置条件：
     * 只对 zip 拦、对 git 放行，会让同一件事在两条入口上得到不同结论。
     */
    private final boolean requireRegistry;

    public PluginPackageIntakeService(@Qualifier("npmRegistryHttpAdapter") NpmRegistryPort npmRegistry,
                                      PluginPackageArchiveExtractor archiveExtractor,
                                      NpmTarballNormalizer tarballNormalizer,
                                      PluginMetadataParser metadataParser,
                                      PluginIconPrecheck iconPrecheck,
                                      com.scb.dshhub.config.PluginBuildProperties buildProperties,
                                      com.scb.dshhub.domain.plugin.validation.ArchiveLimits archiveLimits,
                                      @Value("${dshhub.plugin.preview.require-registry:"
                                              + "${dshhub.plugin.upload.require-registry:true}}")
                                      boolean requireRegistry) {
        this.npmRegistry = Objects.requireNonNull(npmRegistry);
        this.archiveExtractor = Objects.requireNonNull(archiveExtractor);
        this.tarballNormalizer = Objects.requireNonNull(tarballNormalizer);
        this.metadataParser = Objects.requireNonNull(metadataParser);
        this.iconPrecheck = Objects.requireNonNull(iconPrecheck);
        this.buildProperties = Objects.requireNonNull(buildProperties);
        this.archiveLimits = Objects.requireNonNull(archiveLimits);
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
        // 构建开启时先用更宽的源码上限解开：判定「要不要构建」必须看到完整清单，
        // 而按产物上限解包会在这一步就拒掉一个合法的大仓库。不构建的包随后按产物上限复核。
        com.scb.dshhub.domain.plugin.validation.ArchiveLimits limits = buildProperties.isEnabled()
                ? buildProperties.sourceLimits(archiveLimits)
                : archiveLimits;
        return prepareWithSource(command,
                archiveExtractor.extract(command.bytes(), command.gitUrl(), limits));
    }

    /**
     * 从已解开的文件清单出发：首次受理与重发共用这一段。
     *
     * <p>与技能侧 {@code SkillPublishService#publishFromEntriesInternal} 的角色一致——
     * 谁产出 entries 不影响后续判定，因此重发不会得到与首次发布不同的校验结论。
     */
    public Prepared prepare(List<PackageEntry> entries, PluginSubmitSource source,
                            PluginSubmitSource submissionSource) {
        requirePublishChannel();
        PackageEntry packageJson = PackageEntries.findRootFile(entries, PACKAGE_JSON)
                .orElseThrow(() -> new DomainBadRequestException(
                        "error.plugin.publish.packageJson.notFound"));
        // 清单只解析这一次：校验、受理与快照都用同一份元数据，不重复解析同一份字节。
        PluginMetadata metadata = metadataParser.parse(packageJson.content());
        // 图标：与预览共用同一条规则，同一个包换入口不会得到不同结论。
        iconPrecheck.requireValid(entries, metadata);
        String readme = readmeOf(entries);
        NpmTarballNormalizer.NormalizedTarball normalized = tarballNormalizer.normalize(entries);
        return new Prepared(source, submissionSource, metadata.name(), metadata.version(),
                normalized.bytes(), normalized.sha512(), List.copyOf(entries),
                warningsFor(normalized.entryCount(), normalized.uncompressedBytes()),
                null, null, null, null,
                readme, presentationOf(metadata.withBody(readme)), metadata);
    }

    private Prepared prepareWithSource(PluginPackageCommand command,
                                       PluginPackageArchiveExtractor.ExtractionResult extraction) {
        PluginSubmitSource source = extraction.isGit() ? PluginSubmitSource.GIT : PluginSubmitSource.ZIP;
        Prepared base = prepare(extraction.entries(), source, source);
        if (!extraction.isGit()) {
            return base;
        }
        return new Prepared(base.source(), base.submissionSource(), base.packageName(), base.version(),
                base.tarball(), base.sha512(), base.entries(), base.warnings(),
                extraction.repositoryUrl(),
                extraction.ref() == null ? null : extraction.ref().branch(),
                extraction.ref() == null ? null : extraction.ref().commit(),
                extraction.ref() == null ? null : extraction.ref().resolvedAt(),
                base.readme(), base.presentation(), base.metadata());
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

    /**
     * 包内正文：README 是插件的「详细概览」兜底来源，与技能侧读 {@code SKILL.md} 同角色。
     *
     * <p>读取与截断交给 {@link PluginPackagePresentation}：预览页展示的正文必须与这里上架的
     * 那一份逐字符一致，两处各写一遍截断迟早会分叉。
     */
    private String readmeOf(List<PackageEntry> entries) {
        return PluginPackagePresentation.readme(entries);
    }

    /**
     * 把包内元数据压成发布页要预填的三项。
     *
     * <p>{@code overview} 的截断同样在 {@link PluginPackagePresentation}：README 允许 10 万字符，
     * 而概览编辑器只接受 2 万，直接透传会让用户点开编辑器就撞校验。
     */
    private Presentation presentationOf(PluginMetadata metadata) {
        return new Presentation(metadata.displayName(), metadata.shortDescription(),
                PluginPackagePresentation.overview(metadata));
    }

    /**
     * 需要用户确认的提示集合，来源无关（zip / git / 重发产生同一套判定）。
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
