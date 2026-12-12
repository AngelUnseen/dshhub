package com.scb.dshhub.infra.plugin.git;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;


import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 浅克隆结果 → 规范化包内容（design §3.4.1 克隆约束）。
 *
 * <p>仓库根目录就是包根目录；不探测子目录、不做路径候选。
 * 排除 {@code .git}，拒绝符号链接、子模块（{@code .gitmodules}）与超限包，
 * 防止仓库内 symlink 指到根目录外或克隆出预期外的内容。
 */
public final class GitTreeReader {

    private GitTreeReader() {
    }

    public static List<PackageEntry> read(Path root, ArchiveLimits limits) {
        if (root == null || !Files.isDirectory(root)) {
            throw unsafe("TREE_MISSING", "");
        }
        if (Files.exists(root.resolve(".gitmodules"))) {
            throw unsafe("SUBMODULE", ".gitmodules");
        }
        List<PackageEntry> files = new ArrayList<>();
        long totalBytes = 0L;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path path : walk.toList()) {
                if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    if (Files.isSymbolicLink(path)) {
                        throw unsafe("SYMLINK", relative(root, path));
                    }
                    continue;
                }
                if (Files.isSymbolicLink(path)) {
                    throw unsafe("SYMLINK", relative(root, path));
                }
                String relative = relative(root, path);
                if (relative.isEmpty() || isGitInternal(relative)) {
                    continue;
                }
                if (files.size() >= limits.maxEntries()) {
                    throw unsafe("TOO_MANY_ENTRIES", relative);
                }
                byte[] bytes = Files.readAllBytes(path);
                totalBytes += bytes.length;
                if (totalBytes > limits.maxUncompressedBytes() || bytes.length > limits.maxEntryBytes()) {
                    throw unsafe("TREE_TOO_LARGE", relative);
                }
                String posixPath = relative.replace('\\', '/');
                files.add(new PackageEntry(posixPath, bytes, bytes.length,
                        PackageEntries.contentTypeOf(posixPath)));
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
        String normalized = relative.replace('\\', '/').toLowerCase(Locale.ROOT);
        return normalized.equals(".git") || normalized.startsWith(".git/");
    }

    private static String relative(Path root, Path path) {
        String value = root.relativize(path).toString().replace('\\', '/');
        return value.startsWith("./") ? value.substring(2) : value;
    }

    private static LocalizedDomainException unsafe(String reason, String entryPath) {
        return new DomainBadRequestException("plugin.error.archiveUnsafe", "PLUGIN_ARCHIVE_UNSAFE", java.util.Map.of("reason", reason, "entryPath", entryPath));
    }
}
