package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitPreflightResult;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.infra.plugin.git.GitTreeReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** 只读取默认分支对应的文件树，包校验由 ZIP 和 Git 共用。 */
@Service
public class PluginGitPreviewSource {

    private final GitSourceResolver resolver;
    private final ArchiveLimits limits;

    public PluginGitPreviewSource(GitSourceResolver resolver, ArchiveLimits limits) {
        this.resolver = Objects.requireNonNull(resolver);
        this.limits = Objects.requireNonNull(limits);
    }

    public record Result(GitResolvedRef ref, List<PackageEntry> entries) {
    }

    public Result preview(GitCloneUrl url) {
        GitPreflightResult check = resolver.preflight(url);
        if (!check.ok() || check.resolved() == null) {
            throw GitErrors.preflightFailed(check.errorCode(), url);
        }
        return export(url, check.resolved());
    }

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
            return new Result(ref, GitTreeReader.read(tree, limits));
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
