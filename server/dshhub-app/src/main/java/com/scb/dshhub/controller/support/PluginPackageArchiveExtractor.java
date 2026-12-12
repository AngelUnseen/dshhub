package com.scb.dshhub.controller.support;

import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.service.plugin.PluginGitPreviewSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * 插件包来源提取：ZIP 读上传字节，Git 读默认分支的文件树。
 *
 * <p>与技能侧 {@link SkillPackageArchiveExtractor} 同角色：只负责「把包内的文件取出来」，
 * 不解析 {@code package.json}、不判定包是否合规——那些规则在
 * {@link com.scb.dshhub.service.plugin.PluginPackageValidator} 与
 * {@link com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser} 里，
 * 预览、受理、物化三条路径共用同一份，换入口不会得到不同结论。
 *
 * <p>两条来源的差异只到「怎么拿到字节」为止，返回的 {@link ExtractionResult} 之后完全同形。
 */
@Component
public class PluginPackageArchiveExtractor {

    /** 上传包上限 50 MiB（design §14 / PRD §6.2）。 */
    public static final long MAX_UPLOAD_BYTES = 50L * 1024L * 1024L;

    /** 一次提取的结果：包内文件清单 + 来源坐标（ZIP 来源的两项为 {@code null}）。 */
    public record ExtractionResult(List<PackageEntry> entries, String repositoryUrl, GitResolvedRef ref) {

        public boolean isGit() {
            return ref != null;
        }
    }

    private final SafeZipExtractor zipExtractor;
    private final ArchiveLimits archiveLimits;
    private final PluginGitPreviewSource gitPreviewSource;
    private final GitSourceConfig gitSourceConfig;

    public PluginPackageArchiveExtractor(SafeZipExtractor zipExtractor,
                                         ArchiveLimits archiveLimits,
                                         PluginGitPreviewSource gitPreviewSource,
                                         GitSourceConfig gitSourceConfig) {
        this.zipExtractor = Objects.requireNonNull(zipExtractor);
        this.archiveLimits = Objects.requireNonNull(archiveLimits);
        this.gitPreviewSource = Objects.requireNonNull(gitPreviewSource);
        this.gitSourceConfig = gitSourceConfig == null ? GitSourceConfig.disabled() : gitSourceConfig;
    }

    /**
     * 从 multipart 入参提取：有仓库地址走 Git，否则读上传的包文件。
     *
     * @throws IllegalArgumentException 两个来源都为空，或解包/仓库读取以参数性问题失败
     */
    public ExtractionResult extract(MultipartFile file, String gitUrl) throws IOException {
        return extract(file == null ? null : file.getBytes(), gitUrl);
    }

    /**
     * 从字节提取：受理侧的包字节已经离开 multipart，仍走同一条判定。
     *
     * @param bytes  ZIP 字节；Git 来源为 {@code null}
     * @param gitUrl 仓库地址；ZIP 来源为 {@code null} 或空白
     * @throws IllegalArgumentException 两个来源都为空
     * @throws DomainPayloadTooLargeException 上传字节超过 {@link #MAX_UPLOAD_BYTES}
     */
    public ExtractionResult extract(byte[] bytes, String gitUrl) {
        if (gitUrl != null && !gitUrl.isBlank()) {
            GitCloneUrl url = GitCloneUrl.parse(gitUrl, gitSourceConfig);
            PluginGitPreviewSource.Result result = gitPreviewSource.preview(url);
            return new ExtractionResult(result.entries(), url.canonicalUrl(), result.ref());
        }
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("A plugin package file or a git repository URL is required");
        }
        if (bytes.length > MAX_UPLOAD_BYTES) {
            throw new DomainPayloadTooLargeException("plugin.error.archiveTooLarge",
                    "PLUGIN_ARCHIVE_TOO_LARGE",
                    Map.of("actualBytes", bytes.length, "limitBytes", MAX_UPLOAD_BYTES));
        }
        return new ExtractionResult(
                zipExtractor.extract(new ByteArrayInputStream(bytes), archiveLimits, bytes.length),
                null, null);
    }
}
