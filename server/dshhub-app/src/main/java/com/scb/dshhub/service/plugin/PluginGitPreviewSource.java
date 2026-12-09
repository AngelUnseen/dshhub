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
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.git.GitTreeReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * Git 来源的预检：一次 ls-remote 检查 + 一次浅克隆导出 + 规范化。
 *
 * <p>检查与取物合成一个动作是刻意的。分两步（先 preflight 再 inspect）意味着两次远端往返，
 * 两次之间仓库可能被推了新提交，用户看到的 checks 与实际打包的 commit 不是同一个——
 * 这正是"版本指纹"要消除的不一致。这里 {@code preflight} 返回的 {@code resolved}
 * 直接作为导出用的 ref，检查过的 commit 就是打进去的 commit。
 *
 * <p>检查不通过时<b>不克隆</b>，也不产生制品：返回 {@code ok=false} + 稳定 errorCode，
 * 调用方按 200 报告处理，不写预检行、不落对象。
 */
@Service
public class PluginGitPreviewSource {

    private final GitSourceResolver resolver;
    private final ArchiveLimits limits;
    private final PluginPackageInspector inspector;
    private final PluginMetadataParser metadataParser;

    public PluginGitPreviewSource(GitSourceResolver resolver, ArchiveLimits limits,
                                  PluginPackageInspector inspector,
                                  PluginMetadataParser metadataParser) {
        this.resolver = Objects.requireNonNull(resolver);
        this.limits = Objects.requireNonNull(limits);
        this.inspector = Objects.requireNonNull(inspector);
        this.metadataParser = Objects.requireNonNull(metadataParser);
    }

    /**
     * 预检产物。
     *
     * <p>{@code ok=false} 时除 {@code checks}/{@code transport}/{@code errorCode} 外全部为 null/0。
     */
    public record Result(boolean ok,
                         Map<String, Boolean> checks,
                         String transport,
                         String errorCode,
                         String packageName,
                         String version,
                         GitResolvedRef ref,
                         byte[] tarball,
                         String sha512,
                         int entryCount,
                         long uncompressedBytes,
                         String displayName,
                         String shortDescription,
                         String overview) {

        public Result {
            checks = checks == null ? Map.of() : Map.copyOf(checks);
        }

        @Override
        public byte[] tarball() {
            return tarball == null ? null : tarball.clone();
        }
    }

    public Result preview(GitCloneUrl url) {
        GitPreflightResult check = resolver.preflight(url);
        Map<String, Boolean> checks = toChecks(check.checks());
        if (!check.ok() || check.resolved() == null) {
            return new Result(false, checks, check.transport() == null ? null : check.transport().wireValue(),
                    check.errorCode(), null, null, null, null, null, 0, 0L, null, null, null);
        }
        return export(url, check.resolved(), checks, check.transport() == null ? null
                : check.transport().wireValue());
    }

    /** 浅克隆导出后读根目录 package.json、校验图标、规范化成 tarball。 */
    private Result export(GitCloneUrl url, GitResolvedRef ref, Map<String, Boolean> checks,
                          String transport) {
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
            } catch (DomainBadRequestException e) {
                throw GitErrors.packageNotFound(ref.commit());
            }
            // 与 ZIP 上传路径同一条规则：仓库根目录缺 cordis.patch.yml 的包不上架。
            // 两个入口（ZIP / Git）各自定位自己的归档，规则本身只在这里定义一次。
            inspector.requireBundlePatch(
                    archive.findRootFile(PluginPackageInspector.BUNDLE_PATCH_FILE).isPresent());
            if (metadata.declaresIcon()) {
                String declared = metadata.iconPath().replaceAll("^\\./+", "");
                var iconFile = archive.find(declared);
                if (iconFile.isEmpty()) {
                    iconFile = archive.findRootFile(declared.substring(declared.lastIndexOf('/') + 1));
                }
                var icon = inspector.validateIcon(iconFile.map(file -> file.bytes()).orElse(null));
                if (!icon.valid()) {
                    throw new DomainBadRequestException("plugin.error.iconInvalid",
                            "PLUGIN_VALIDATION_ICON_INVALID", Map.of("reason", icon.reason(),
                            "actualType", icon.extension() == null ? "" : icon.extension(),
                            "limitBytes", PluginPackageInspector.MAX_ICON_BYTES));
                }
            }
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
            return new Result(true, checks, transport, null, metadata.name(), metadata.version(), ref,
                    normalized.bytes(), normalized.sha512(), normalized.entryCount(),
                    normalized.uncompressedBytes(), presented.displayName(),
                    presented.shortDescription(), overview);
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

    /** 检查项顺序即前端展示顺序，固定成 LinkedHashMap，避免地图序漂移。 */
    private static Map<String, Boolean> toChecks(GitPreflightResult.Checks source) {
        Map<String, Boolean> checks = new LinkedHashMap<>();
        if (source == null) {
            return checks;
        }
        checks.put("urlParsed", source.urlParsed());
        checks.put("hostAllowed", source.hostAllowed());
        checks.put("dnsSafe", source.dnsSafe());
        checks.put("handshakeOk", source.handshakeOk());
        checks.put("hostKeyVerified", source.hostKeyVerified());
        checks.put("authOk", source.authOk());
        checks.put("repoExists", source.repoExists());
        checks.put("defaultBranchFound", source.defaultBranchFound());
        return checks;
    }
}
