package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitPreflightResult;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.git.GitTreeReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * Git 来源的预检：一次 ls-remote 检查 + 一次浅克隆导出 + 规范化。
 *
 * <p>检查与取物合成一个动作是刻意的。分两步（先 preflight 再 inspect）意味着两次远端往返，
 * 两次之间仓库可能被推了新提交，用户看到的结论与实际打包的 commit 不是同一个——
 * 这正是"版本指纹"要消除的不一致。这里 {@code preflight} 返回的 {@code resolved}
 * 直接作为导出用的 ref，检查过的 commit 就是打进去的 commit。
 *
 * <p>检查不通过时<b>不克隆</b>，也不产生制品：按 {@link GitErrors} 的类别抛出 4xx/5xx，
 * 与 ZIP 侧的结构性失败同形（预检只有一种成功形态）。
 */
@Service
public class PluginGitPreviewSource {

    private final GitSourceResolver resolver;
    private final ArchiveLimits limits;
    private final PluginPackageInspector inspector;
    private final PluginMetadataParser metadataParser;
    private final PluginIconPrecheck iconPrecheck;

    public PluginGitPreviewSource(GitSourceResolver resolver, ArchiveLimits limits,
                                  PluginPackageInspector inspector,
                                  PluginMetadataParser metadataParser,
                                  PluginIconPrecheck iconPrecheck) {
        this.resolver = Objects.requireNonNull(resolver);
        this.limits = Objects.requireNonNull(limits);
        this.inspector = Objects.requireNonNull(inspector);
        this.metadataParser = Objects.requireNonNull(metadataParser);
        this.iconPrecheck = Objects.requireNonNull(iconPrecheck);
    }

    /**
     * 预检产物。
     *
     * <p>只有成功形态：失败一律抛异常，因此不存在"部分字段为 null"的分支。
     */
    public record Result(String packageName,
                         String version,
                         GitResolvedRef ref,
                         byte[] tarball,
                         String sha512,
                         int entryCount,
                         long uncompressedBytes,
                         String displayName,
                         String shortDescription,
                         String overview,
                         com.scb.dshhub.infra.plugin.archive.PackageArchive archive) {

        public Result {
            Objects.requireNonNull(tarball, "tarball");
        }

        @Override
        public byte[] tarball() {
            return tarball.clone();
        }
    }

    public Result preview(GitCloneUrl url) {
        GitPreflightResult check = resolver.preflight(url);
        if (!check.ok() || check.resolved() == null) {
            throw GitErrors.preflightFailed(check.errorCode(), url);
        }
        return export(url, check.resolved());
    }

    /** 浅克隆导出后读根目录 package.json、校验图标、规范化成 tarball。 */
    private Result export(GitCloneUrl url, GitResolvedRef ref) {
        Path root;
        try {
            root = Files.createTempDirectory("dshhub-git-preview-");
        } catch (IOException e) {
            throw new IllegalStateException("failed to prepare git preview workspace", e);
        }
        try {
            Path tree = root.resolve("tree");
            resolver.exportTree(url, ref, tree, Duration.ofSeconds(60));
            var archive = GitTreeReader.read(tree, limits);
            var packageJson = archive.find("package.json")
                    .orElseThrow(() -> GitErrors.packageNotFound(ref.commit()));
            PluginMetadata metadata;
            try {
                metadata = metadataParser.parse(packageJson.bytes());
            } catch (LocalizedDomainException e) {
                throw GitErrors.packageNotFound(ref.commit());
            }
            // 与 ZIP 上传路径同一条规则：仓库根目录缺 cordis.patch.yml 的包不上架。
            // 两个入口（ZIP / Git）各自定位自己的归档，规则本身只在这里定义一次。
            inspector.requireBundlePatch(
                    archive.findRootFile(PluginPackageInspector.BUNDLE_PATCH_FILE).isPresent());
            // 图标：与 ZIP 侧共用同一条"声明 → 定位 → 校验"规则。
            iconPrecheck.requireValid(archive, metadata);
            var normalized = new NpmTarballNormalizer().normalize(archive);
            // 展示信息随预检一起返回，发布页才能像技能页那样「选完来源就预填」。
            var presented = metadata.withBody(archive.findReadme()
                    .map(file -> new String(file.bytes(), StandardCharsets.UTF_8))
                    .map(raw -> raw.length() <= PluginPackageInspector.MAX_README_CHARS
                            ? raw : raw.substring(0, PluginPackageInspector.MAX_README_CHARS))
                    .orElse(null));
            String overview = presented.overview();
            if (overview != null && overview.length() > PluginMetadata.MAX_OVERVIEW_LENGTH) {
                overview = overview.substring(0, PluginMetadata.MAX_OVERVIEW_LENGTH);
            }
            return new Result(metadata.name(), metadata.version(), ref,
                    normalized.bytes(), normalized.sha512(), normalized.entryCount(),
                    normalized.uncompressedBytes(), presented.displayName(),
                    presented.shortDescription(), overview, archive);
        } finally {
            try (var paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // 临时目录清理失败不影响预检结果；操作系统会回收。
                    }
                });
            } catch (IOException ignored) {
                // 同上。
            }
        }
    }
}
