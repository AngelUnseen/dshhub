package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginErrorGuidance;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.infra.plugin.archive.TarGzPackageReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;

/** Downloads and checks the exact npm artifact before the acceptance transaction. */
public class PluginNpmPreflight {
    public record Result(String packageName, String version, Instant resolvedAt,
                         byte[] tarball, String sha512) {
        public Result { tarball = tarball.clone(); }
        @Override public byte[] tarball() { return tarball.clone(); }
    }

    private final NpmRegistryPort registry;
    private final TarGzPackageReader reader;
    private final PluginPackageInspector inspector;
    private final PluginMetadataParser metadataParser;
    private final ArchiveLimits limits;

    public PluginNpmPreflight(NpmRegistryPort registry, TarGzPackageReader reader,
                              PluginPackageInspector inspector, PluginMetadataParser metadataParser,
                              ArchiveLimits limits) {
        this.registry = Objects.requireNonNull(registry);
        this.reader = Objects.requireNonNull(reader);
        this.inspector = Objects.requireNonNull(inspector);
        this.metadataParser = Objects.requireNonNull(metadataParser);
        this.limits = Objects.requireNonNull(limits);
    }

    public Result inspect(String packageName, Instant resolvedAt) {
        var metadata = registry.resolveLatest(packageName);
        String version = metadata.version();
        if (version == null || version.isBlank()) {
            throw new PluginApiException("PLUGIN_NPM_PRERELEASE_ONLY", "plugin.error.npmPrereleaseOnly",
                    Map.of("packageName", packageName, "latestPrerelease", "",
                            PluginErrorGuidance.DETAILS_KEY, PluginErrorGuidance.NONE.code()));
        }
        Path tarball;
        try {
            tarball = Files.createTempFile("dshhub-npm-preflight-", ".tgz");
        } catch (IOException e) {
            throw new IllegalStateException("failed to prepare npm preflight file", e);
        }
        try {
            registry.downloadTarball(packageName, version, tarball);
            var archive = reader.read(tarball, limits);
            var packageJson = archive.findRootFile("package.json")
                    .orElseThrow(() -> new PluginApiException("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
                            "plugin.error.invalidPackage"));
            var packageMetadata = metadataParser.parse(packageJson.bytes());
            if (!packageName.equals(packageMetadata.name()) || !version.equals(packageMetadata.version())) {
                throw new PluginApiException("PLUGIN_VALIDATION_NAME_MISMATCH",
                        "plugin.error.packageNameMismatch");
            }
            if (packageMetadata.declaresIcon()) {
                String declared = packageMetadata.iconPath().replaceAll("^\\./+", "");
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
            byte[] bytes = Files.readAllBytes(tarball);
            return new Result(packageName, version, resolvedAt, bytes, sha512(bytes));
        } catch (IOException e) {
            throw new IllegalStateException("failed to read npm preflight tarball", e);
        } finally {
            try { Files.deleteIfExists(tarball); } catch (IOException ignored) { }
        }
    }

    private static String sha512(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-512 is required", e);
        }
    }
}
