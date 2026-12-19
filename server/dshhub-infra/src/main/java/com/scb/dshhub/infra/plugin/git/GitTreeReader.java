package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.validation.PackageRawFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 浅克隆结果 → 原始条目清单（design §3.4.1 克隆约束）。
 *
 * <p>仓库根目录就是包根目录；不探测子目录、不做路径候选。本类只负责「从文件系统把条目取出来」，
 * 并守住树读取特有的两条红线：符号链接整包拒绝、子模块（{@code .gitmodules}）整包拒绝——仓库里
 * symlink 可以指到根目录外，子模块的内容根本不在树里，两者都不能当普通文件放过去。
 *
 * <p>路径归一化、系统垃圾跳过、{@code .git} 拒绝与 {@code PackageEntry} 构造由
 * {@code PluginPackageArchiveExtractor#toEntries} 统一做，zip 与 git 因此共用同一套规则。
 * clone 自带的 {@code .git} 目录在读之前整棵跳过：那是平台的管件，不是包内容。
 */
public final class GitTreeReader {

    private GitTreeReader() {
    }

    public static List<PackageRawFile> read(Path root, PluginPublishProperties limits) {
        if (root == null || !Files.isDirectory(root)) {
            throw unsafe("TREE_MISSING", "");
        }
        if (Files.exists(root.resolve(".gitmodules"))) {
            throw unsafe("SUBMODULE", ".gitmodules");
        }
        List<PackageRawFile> files = new ArrayList<>();
        long totalBytes = 0L;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.toList()) {
                // 不跟随链接判定：symlink 到目录外也一样要拒，先拒再谈是不是普通文件。
                if (Files.isSymbolicLink(path)) {
                    throw unsafe("SYMLINK", relative(root, path));
                }
                if (!Files.isRegularFile(path)) {
                    continue;
                }
                String relative = relative(root, path);
                if (relative.isEmpty() || isGitInternal(relative)) {
                    continue;
                }
                if (files.size() >= limits.getMaxFileCount()) {
                    throw unsafe("TOO_MANY_ENTRIES", relative);
                }
                byte[] bytes = Files.readAllBytes(path);
                totalBytes += bytes.length;
                if (totalBytes > limits.getMaxPackageSize() || bytes.length > limits.getMaxSingleFileSize()) {
                    throw unsafe("TREE_TOO_LARGE", relative);
                }
                files.add(new PackageRawFile(relative, bytes));
            }
        } catch (IOException e) {
            throw new IllegalStateException("failed to read the cloned git tree", e);
        }
        if (files.isEmpty()) {
            throw unsafe("EMPTY_TREE", "");
        }
        return files;
    }

    private static boolean isGitInternal(String relative) {
        String normalized = relative.replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        return normalized.equals(".git") || normalized.startsWith(".git/");
    }

    private static String relative(Path root, Path path) {
        String value = root.relativize(path).toString().replace('\\', '/');
        return value.startsWith("./") ? value.substring(2) : value;
    }

    private static LocalizedDomainException unsafe(String reason, String entryPath) {
        return new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE",
                Map.of("reason", reason, "entryPath", entryPath));
    }
}
