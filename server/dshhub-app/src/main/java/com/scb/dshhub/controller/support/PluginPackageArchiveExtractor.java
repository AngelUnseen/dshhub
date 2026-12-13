package com.scb.dshhub.controller.support;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.domain.shared.validation.PackagePaths;
import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.infra.plugin.git.GitRepositorySource;
import com.scb.dshhub.infra.plugin.git.GitResolvedRef;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * 插件包来源提取：把上传字节或仓库默认分支转成同一份包内文件清单。
 *
 * <p>与技能侧 {@link SkillPackageArchiveExtractor} 同角色、同结构：一个类里做完「取字节 →
 * 逐条判定 → 构造 {@code PackageEntry}」，不解析 {@code package.json}、不判定包是否合规
 * ——那些规则在 {@link com.scb.dshhub.domain.plugin.validation.PluginPackageValidator} 与
 * {@link com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser} 里，预览、受理、物化三条路径共用同一份。
 *
 * <p><b>本类是唯一构造 {@code PackageEntry} 的地方。</b>zip 与 git 只负责把
 * {@link PackageRawFile}（原始条目名 + 字节）交出来；路径归一化、系统垃圾跳过、
 * {@code .git} 拒绝、资源上限、同名折叠与 MIME 全部收在 {@link #toEntries} 里：
 * 同一个仓库"填地址"和"传 zip"必须得到同一份清单，否则会算出两个 sha512、两个制品。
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
    private final GitRepositorySource gitRepositorySource;

    public PluginPackageArchiveExtractor(SafeZipExtractor zipExtractor,
                                         ArchiveLimits archiveLimits,
                                         GitRepositorySource gitRepositorySource) {
        this.zipExtractor = Objects.requireNonNull(zipExtractor);
        this.archiveLimits = Objects.requireNonNull(archiveLimits);
        this.gitRepositorySource = Objects.requireNonNull(gitRepositorySource);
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
        return extract(bytes, gitUrl, archiveLimits);
    }

    /**
     * 同上，但按调用方给的上限判资源。
     *
     * <p>为什么需要这一版：判断「这个包要不要服务端构建」必须先解开包看清单，而源码树天然
     * 比产物大（{@code test/}、fixture 都在）。受理侧因此先用<b>更宽</b>的源码上限解开，
     * 等判定出不构建（也就是作者交的确实是产物）之后，再按发布包上限复核一次——
     * 顺序换过来就只能二选一：要么误拒大仓库，要么放宽产物上限。
     *
     * @param limits 资源上限；{@code null} 时用本类默认的发布包上限
     */
    public ExtractionResult extract(byte[] bytes, String gitUrl, ArchiveLimits limits) {
        ArchiveLimits applied = limits == null ? archiveLimits : limits;
        if (gitUrl != null && !gitUrl.isBlank()) {
            // 地址归一、白名单、预检、clone、临时目录、清理全在 infra；这里只拿结果。
            GitRepositorySource.Export source = gitRepositorySource.export(gitUrl);
            // 仓库根就是包根：不剥离顶层目录，剥离会让「根目录必须有 package.json」的判定漂移。
            return new ExtractionResult(toEntries(source.files(), applied), source.canonicalUrl(), source.ref());
        }
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("A plugin package file or a git repository URL is required");
        }
        if (bytes.length > MAX_UPLOAD_BYTES) {
            throw new DomainPayloadTooLargeException("plugin.error.archiveTooLarge",
                    "PLUGIN_ARCHIVE_TOO_LARGE",
                    Map.of("actualBytes", bytes.length, "limitBytes", MAX_UPLOAD_BYTES));
        }
        List<PackageEntry> entries = PackageEntries.stripSingleRootDirectory(
                // 与技能侧同一份归一化：「压缩文件夹本身」会多出一层顶层目录，不剥离的话
                // 包根找不到 package.json / 补丁 / 入口文件，制品也会变成 package/<dir>/package.json。
                toEntries(zipExtractor.read(new ByteArrayInputStream(bytes), applied, bytes.length), applied));
        if (entries.isEmpty()) {
            throw archiveUnsafe("EMPTY_ARCHIVE", "");
        }
        return new ExtractionResult(entries, null, null);
    }

    /**
     * 原始条目 → 包内文件清单：<b>两条来源唯一的转换点</b>。
     *
     * <p>判定顺序固定，换来源不换结论：归一化 → 系统垃圾 → {@code .git}/{@code .gitmodules}
     * → 条数 → 单文件 → 总量 → 同名折叠。同名条目保留先出现的那一份（与原先 zip 侧一致）。
     */
    private List<PackageEntry> toEntries(List<PackageRawFile> files, ArchiveLimits limits) {
        Map<String, PackageEntry> collected = new LinkedHashMap<>();
        long totalBytes = 0L;
        for (PackageRawFile file : files) {
            String path = normalizeEntryPath(file.path());
            if (PackageEntries.isSkippedMetadata(path)) {
                continue;
            }
            if (path.equals(".git") || path.startsWith(".git/")) {
                throw archiveUnsafe("GIT_DIRECTORY", path);
            }
            if (path.equals(".gitmodules")) {
                throw archiveUnsafe("SUBMODULE", path);
            }
            if (collected.size() + 1 > limits.maxEntries()) {
                throw limitExceeded("maxEntries", limits.maxEntries(), collected.size() + 1L);
            }
            byte[] content = file.bytes();
            totalBytes += content.length;
            if (content.length > limits.maxEntryBytes()) {
                throw tooLarge(content.length, limits.maxEntryBytes());
            }
            if (totalBytes > limits.maxUncompressedBytes()) {
                throw limitExceeded("maxUncompressedBytes", limits.maxUncompressedBytes(), totalBytes);
            }
            collected.putIfAbsent(path, new PackageEntry(path, content, content.length,
                    PackageEntries.contentTypeOf(path)));
        }
        return new ArrayList<>(collected.values());
    }

    /**
     * 条目名归一化 + 越界判定。
     *
     * <p>规则本体在 {@link PackagePaths}：反斜杠、{@code ./} 前缀、{@code //} 与结尾斜杠按打包
     * 工具的书写习惯修正，只有真正越界（NUL、绝对路径、盘符、{@code ..}）才拒绝。这里只把
     * 分类映射成本接口对外约定的 {@code reason}，不改判定。
     */
    private String normalizeEntryPath(String rawPath) {
        try {
            return PackagePaths.normalize(rawPath);
        } catch (PackagePaths.UnsafePathException unsafePath) {
            throw archiveUnsafe(reasonOf(unsafePath.reason()), sanitizeForMessage(rawPath));
        }
    }

    /** {@link PackagePaths.Unsafe} → 已对外发布的 reason 名（前端按它做文案分支）。 */
    private static String reasonOf(PackagePaths.Unsafe reason) {
        return switch (reason) {
            case EMPTY -> "EMPTY_ENTRY";
            case NUL_BYTE -> "NUL_BYTE";
            case ABSOLUTE -> "ABSOLUTE_PATH";
            case DRIVE_OR_SCHEME -> "DOS_NAME";
            case TRAVERSAL -> "PATH_TRAVERSAL";
        };
    }

    private static String sanitizeForMessage(String rawPath) {
        String truncated = rawPath.length() > 200 ? rawPath.substring(0, 200) : rawPath;
        return truncated.replaceAll("[\\p{Cntrl}]", "?");
    }

    private LocalizedDomainException archiveUnsafe(String reason, String entryPath) {
        return new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE",
                Map.of("reason", reason, "entryPath", entryPath == null ? "" : entryPath));
    }

    private LocalizedDomainException tooLarge(long actual, long limit) {
        return new DomainPayloadTooLargeException("plugin.error.archiveTooLarge", "PLUGIN_ARCHIVE_TOO_LARGE",
                Map.of("actualBytes", actual, "limitBytes", limit));
    }

    private LocalizedDomainException limitExceeded(String limitName, long limitValue, long actualValue) {
        return new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded", "PLUGIN_ARCHIVE_LIMIT_EXCEEDED",
                Map.of("limit", limitName, "limitValue", limitValue, "actualValue", actualValue));
    }
}
