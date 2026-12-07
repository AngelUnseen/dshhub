package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginErrorGuidance;
import com.scb.dshhub.domain.plugin.source.GitCloneUrl;
import com.scb.dshhub.domain.plugin.source.GitErrors;
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceResolver;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.infra.plugin.git.GitTreeReader;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.Objects;
import java.util.Map;

/** Resolves the actual Git package coordinates before an acceptance row is written. */
public class PluginGitPreflight {
    private final GitSourceResolver resolver;
    private final ArchiveLimits limits;
    private final PluginPackageInspector inspector;
    private final PluginMetadataParser metadataParser;

    public PluginGitPreflight(GitSourceResolver resolver, ArchiveLimits limits,
                              PluginPackageInspector inspector,
                              PluginMetadataParser metadataParser) {
        this.resolver = Objects.requireNonNull(resolver);
        this.limits = Objects.requireNonNull(limits);
        this.inspector = Objects.requireNonNull(inspector);
        this.metadataParser = Objects.requireNonNull(metadataParser);
    }

    public record Result(String packageName, String version, GitResolvedRef ref,
                         byte[] tarball, String sha512) {
        public Result {
            tarball = tarball == null ? null : tarball.clone();
        }

        public Result(String packageName, String version, GitResolvedRef ref) {
            this(packageName, version, ref, null, null);
        }

        @Override
        public byte[] tarball() {
            return tarball == null ? null : tarball.clone();
        }
    }

    public Result inspect(GitCloneUrl url) {
        GitResolvedRef ref = resolver.resolve(url);
        Path root;
        try {
            root = Files.createTempDirectory("dshhub-git-preflight-");
        } catch (IOException e) {
            throw new IllegalStateException("failed to prepare git preflight workspace", e);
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
            if (metadata.declaresIcon()) {
                String declared = metadata.iconPath().replaceAll("^\\./+", "");
                var iconFile = archive.find(declared);
                if (iconFile.isEmpty()) {
                    iconFile = archive.findRootFile(declared.substring(declared.lastIndexOf('/') + 1));
                }
                var icon = inspector.validateIcon(iconFile.map(file -> file.bytes()).orElse(null));
                if (!icon.valid()) {
                    throw new PluginApiException("PLUGIN_VALIDATION_ICON_INVALID", "plugin.error.iconInvalid",
                            Map.of("reason", icon.reason(), "actualType",
                                    icon.extension() == null ? "" : icon.extension(),
                                    "limitBytes", PluginPackageInspector.MAX_ICON_BYTES,
                                    PluginErrorGuidance.DETAILS_KEY,
                                    PluginErrorGuidance.FIX_PACKAGE_JSON.code()));
                }
            }
            var normalized = new NpmTarballNormalizer().normalize(archive);
            return new Result(metadata.name(), metadata.version(), ref,
                    normalized.bytes(), normalized.sha512());
        } finally {
            try (var paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (IOException ignored) { }
                });
            } catch (IOException ignored) { }
        }
    }
}
