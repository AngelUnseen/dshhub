package com.scb.dshhub.controller.support;

import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.domain.shared.validation.PackagePaths;
import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import com.scb.dshhub.infra.plugin.archive.SafeTarballExtractor;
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
 * <p><b>本类是唯一构造 {@code PackageEntry} 的地方。</b>tarball 与 git 只负责把
 * {@link PackageRawFile}（原始条目名 + 字节）交出来；路径归一化、系统垃圾跳过、
 * {@code .git} 拒绝、资源上限、同名折叠与 MIME 全部收在 {@link #toEntries} 里：
 * 同一个仓库"填地址"与"传 npm pack 的 tgz"必须得到同一份清单，否则会算出两个 sha512、两个制品。
 *
 * <p><b>上传只收 tarball</b>（见 {@link #readRaw}）：{@code 1f 8b} 走
 * {@link SafeTarballExtractor}。{@code PK}（zip）不进解包器，直接以
 * {@code PLUGIN_PACKAGE_TGZ_REQUIRED} 拒——一个合法 zip 并非"不安全"，它只是没走
 * {@code npm pack}；让它进解包器再报别的原因，会把作者引到错的排查方向。
 */
@Component
public class PluginPackageArchiveExtractor {

    /** 上传包上限 50 MiB（design §14 / PRD §6.2）。 */
    public static final long MAX_UPLOAD_BYTES = 50L * 1024L * 1024L;

    /** gzip 的 magic：{@code .tgz} 与 {@code .tar.gz} 都是它（{@code npm pack} 的产物就是这个）。 */
    private static final byte[] GZIP_MAGIC = {0x1f, (byte) 0x8b};

    /**
     * zip 的 magic：本地文件头 {@code PK\x03\x04}、空归档 {@code PK\x05\x06}、
     * 分卷 {@code PK\x07\x08} 都以 {@code PK} 起头。
     *
     * <p>本类只拿它来<b>识别并拒绝</b> zip：认出是 zip 才能给出「换个格式」这句话。
     */
    private static final byte[] ZIP_MAGIC = {'P', 'K'};

    /** 一次提取的结果：包内文件清单 + 来源坐标（上传来源的两项为 {@code null}）。 */
    public record ExtractionResult(List<PackageEntry> entries, String repositoryUrl, GitResolvedRef ref) {

        public boolean isGit() {
            return ref != null;
        }
    }

    private final SafeTarballExtractor tarballExtractor;
    private final PluginPublishProperties publishProperties;
    private final GitRepositorySource gitRepositorySource;

    public PluginPackageArchiveExtractor(SafeTarballExtractor tarballExtractor,
                                         PluginPublishProperties publishProperties,
                                         GitRepositorySource gitRepositorySource) {
        this.tarballExtractor = Objects.requireNonNull(tarballExtractor);
        this.publishProperties = Objects.requireNonNull(publishProperties);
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
        return extract(bytes, gitUrl, publishProperties);
    }

    /**
     * 同上，但按调用方给的上限判资源。
     *
     * <p>预览、受理与物化都会走到这里，所以「这是什么载体」只在这里认一次：
     * 同一份字节不该因为调用方不同而得到两种解释。
     *
     * @param limits 资源上限；{@code null} 时用本类默认的发布包上限
     */
    public ExtractionResult extract(byte[] bytes, String gitUrl, PluginPublishProperties limits) {
        PluginPublishProperties applied = limits == null ? publishProperties : limits;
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
                // 与技能侧同一份归一化：「压缩文件夹本身」与 npm 的 package/ 根都会多出一层
                // 顶层目录，不剥离的话包根找不到 package.json / 补丁 / 入口文件，
                // 制品也会变成 package/<dir>/package.json。
                toEntries(readRaw(bytes, applied), applied));
        if (entries.isEmpty()) {
            throw archiveUnsafe("EMPTY_ARCHIVE", "");
        }
        return new ExtractionResult(entries, null, null);
    }

    /**
     * 按 magic bytes 认载体：{@code 1f 8b} 是 gzip（{@code .tgz} / {@code .tar.gz}），{@code PK} 是 zip。
     *
     * <p><b>不认文件名后缀。</b>浏览器与打包工具给出的名字和 MIME 都不可信（{@code .tgz} 常被报成
     * {@code application/gzip}、{@code application/octet-stream} 甚至空字符串），而这几个字节头
     * 只差两位。认不出的字节直接拒，不去猜「大概是 tgz 吧」。
     *
     * <p><b>只收 tarball。</b>zip 走的是 {@code PLUGIN_PACKAGE_TGZ_REQUIRED}：作者多半只是
     * 「把产物目录压了一下」，而正确动作是 {@code npm pack}。让 zip 进解包器能成功，等于
     * 让平台同时维护两条上传口径；拒掉则只有一句话要说，且与 {@code plugin_file}
     * 只存 tarball 的事实一致。
     */
    private List<PackageRawFile> readRaw(byte[] bytes, PluginPublishProperties limits) {
        if (startsWith(bytes, GZIP_MAGIC)) {
            return tarballExtractor.read(new ByteArrayInputStream(bytes), limits);
        }
        if (startsWith(bytes, ZIP_MAGIC)) {
            throw zipNotAccepted();
        }
        // 既不是 gzip 也不是 zip：.rar/.7z、误把 package.json 当包传上来，都落这里。
        throw archiveUnsafe("UNREADABLE", "");
    }

    /** 「换个格式」这条失败唯一的生产点：文案与 details 说同一件事。 */
    private static LocalizedDomainException zipNotAccepted() {
        String reason = "the uploaded bytes are a ZIP archive";
        return new DomainBadRequestException("error.plugin.publish.tgzRequired",
                "PLUGIN_PACKAGE_TGZ_REQUIRED", Map.of("reason", "ZIP_NOT_ACCEPTED"), reason);
    }

    private static boolean startsWith(byte[] bytes, byte[] magic) {
        if (bytes.length < magic.length) {
            return false;
        }
        for (int index = 0; index < magic.length; index++) {
            if (bytes[index] != magic[index]) {
                return false;
            }
        }
        return true;
    }

    /**
     * 原始条目 → 包内文件清单：<b>两条来源唯一的转换点</b>。
     *
     * <p>判定顺序固定，换来源不换结论：归一化 → 系统垃圾 → {@code .git}/{@code .gitmodules}
     * → 条数 → 单文件 → 总量 → 同名折叠。同名条目保留先出现的那一份（与原先 zip 侧一致）。
     */
    private List<PackageEntry> toEntries(List<PackageRawFile> files, PluginPublishProperties limits) {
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
            if (collected.size() + 1 > limits.getMaxFileCount()) {
                throw limitExceeded("maxFileCount", limits.getMaxFileCount(), collected.size() + 1L);
            }
            byte[] content = file.bytes();
            totalBytes += content.length;
            if (content.length > limits.getMaxSingleFileSize()) {
                throw tooLarge(content.length, limits.getMaxSingleFileSize());
            }
            if (totalBytes > limits.getMaxPackageSize()) {
                throw limitExceeded("maxPackageSize", limits.getMaxPackageSize(), totalBytes);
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
