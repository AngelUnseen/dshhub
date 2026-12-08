package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceMemberService;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.namespace.NamespaceType;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * ZIP / FOLDER 的请求内预检：失败必须发生在受理事务之前，且不留下任何写入。
 *
 * <p>两条来源共用同一段预检（{@code prepareUpload}），因此每个用例都按来源参数化：
 * 若哪天有人给其中一条加了「先落库再校验」的分支，这里的 {@code never()} 断言会立刻炸。
 */
class PluginUploadPreflightTest {

    private static final long NAMESPACE_ID = 42L;
    private static final String SLUG = "team-alpha";
    private static final String PACKAGE_NAME = "dsh-plugin-demo";
    private static final String VALID_PACKAGE_JSON = """
            {"name":"dsh-plugin-demo","version":"1.0.0","dsh":{"bundle":"dist/index.js"}}""";

    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private ObjectStorageService storage;
    private NamespaceRepository namespaces;
    private NpmRegistryPort npmRegistry;

    @BeforeEach
    void setUp() {
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        storage = mock(ObjectStorageService.class);
        namespaces = mock(NamespaceRepository.class);
        npmRegistry = mock(NpmRegistryPort.class);
        when(npmRegistry.supportsPublication()).thenReturn(true);
        Namespace namespace = namespace();
        when(namespaces.findBySlug(SLUG)).thenReturn(Optional.of(namespace));
        when(plugins.findLockedActiveByPackageName(anyString())).thenReturn(Optional.empty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"zip", "folder"})
    @DisplayName("a root package.json is mandatory for both upload sources")
    void aMissingRootPackageJsonIsRejected(String source) {
        LocalizedDomainException error = prepareAndCatch(source,
                zip(Map.of("docs/body.md", "no manifest here".getBytes(StandardCharsets.UTF_8))));

        assertThat(error.errorCode()).isEqualTo("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING");
        // 422 桶已拆分：缺少根目录 package.json 属于输入非法，统一 400
        assertThat(error.statusCode()).isEqualTo(400);
        assertThat(error.details()).containsEntry("sourceType", source);
        assertNoAcceptanceWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"zip", "folder"})
    @DisplayName("a package without dsh.bundle is rejected before acceptance")
    void aMissingBundleDeclarationIsRejected(String source) {
        // 包内清单的形态校验在领域侧：它是 DomainBadRequestException，消息码即冻结错误码。
        DomainBadRequestException error = prepareBadRequest(source, zip(Map.of("package.json",
                "{\"name\":\"dsh-plugin-demo\",\"version\":\"1.0.0\"}".getBytes(StandardCharsets.UTF_8))));

        assertThat(error.messageCode()).isEqualTo("PLUGIN_VALIDATION_BUNDLE_DECL_MISSING");
        assertNoAcceptanceWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"zip", "folder"})
    @DisplayName("an unsafe entry path aborts the whole archive, not just that entry")
    void aPathTraversalEntryIsRejected(String source) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("../escape.sh", "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
        entries.put("package.json", VALID_PACKAGE_JSON.getBytes(StandardCharsets.UTF_8));

        LocalizedDomainException error = prepareAndCatch(source, zip(entries));

        assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
        assertNoAcceptanceWrites();
    }

    @ParameterizedTest
    @ValueSource(strings = {"zip", "folder"})
    @DisplayName("bytes that are not a zip at all are rejected as an unreadable archive")
    void unreadableBytesAreRejected(String source) {
        LocalizedDomainException error = prepareAndCatch(source, "this is not a zip".getBytes(StandardCharsets.UTF_8));

        assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_UNSAFE");
        assertNoAcceptanceWrites();
    }

    @Test
    @DisplayName("the entry budget of the archive is enforced during preflight")
    void theEntryBudgetIsEnforced() {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("package.json", VALID_PACKAGE_JSON.getBytes(StandardCharsets.UTF_8));
        entries.put("dist/a.js", "a".getBytes(StandardCharsets.UTF_8));
        entries.put("dist/b.js", "b".getBytes(StandardCharsets.UTF_8));

        PluginSubmitService service = service(new ArchiveLimits(2, 1024L * 1024L, 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L));
        LocalizedDomainException error = catchThrowableOfType(() -> service.prepare(
                PluginSubmitCommand.multipart(SLUG, "PUBLIC", "zip", "demo.zip", zip(entries)),
                "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER)), LocalizedDomainException.class);

        assertThat(error.errorCode()).isEqualTo("PLUGIN_ARCHIVE_LIMIT_EXCEEDED");
        assertNoAcceptanceWrites();
    }

    @Test
    @DisplayName("an upload without bytes is a plain bad request")
    void anEmptyUploadIsABadRequest() {
        DomainBadRequestException error = catchThrowableOfType(() -> service().prepare(
                PluginSubmitCommand.multipart(SLUG, "PUBLIC", "zip", "demo.zip", new byte[0]),
                "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER)), DomainBadRequestException.class);

        assertThat(error).isNotNull();
        assertThat(error.messageCode()).isEqualTo("error.badRequest");
        assertNoAcceptanceWrites();
    }

    @Test
    @DisplayName("upload sources are closed when the deployment cannot publish packages")
    void uploadSourcesAreDisabledWithoutPublication() {
        when(npmRegistry.supportsPublication()).thenReturn(false);

        LocalizedDomainException error = prepareAndCatch("zip", zip(Map.of("package.json",
                VALID_PACKAGE_JSON.getBytes(StandardCharsets.UTF_8))));

        assertThat(error.errorCode()).isEqualTo("PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED");
        assertThat(error.statusCode()).isEqualTo(503);
        assertNoAcceptanceWrites();
    }

    @Test
    @DisplayName("a valid archive passes preflight without creating a version yet")
    void aValidArchiveIsOnlyPrepared() {
        PluginSubmitCommand command = PluginSubmitCommand.multipart(SLUG, "PUBLIC", "zip", "demo.zip",
                zip(Map.of("package.json", VALID_PACKAGE_JSON.getBytes(StandardCharsets.UTF_8),
                        "dist/index.js", "export const a = 1;".getBytes(StandardCharsets.UTF_8))));

        PluginSubmitCommand prepared = service().prepare(command, "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER));

        assertThat(prepared.preparedUpload()).isNotNull();
        assertThat(prepared.preparedUpload().metadata().name()).isEqualTo(PACKAGE_NAME);
        assertThat(prepared.preparedUpload().metadata().version()).isEqualTo("1.0.0");
        assertThat(prepared.preparedUpload().tarball().sha512()).matches("[0-9a-f]{128}");
        // 预检阶段刻意不落库、不写对象：受理事务才是唯一的写入点。
        assertNoAcceptanceWrites();
    }

    @Test
    @DisplayName("accept() re-runs the same preflight when the caller skipped prepare()")
    void acceptRunsTheSamePreflight() {
        LocalizedDomainException error = catchThrowableOfType(() -> service().accept(
                PluginSubmitCommand.multipart(SLUG, "PUBLIC", "folder", "demo.zip",
                        zip(Map.of("body.md", "x".getBytes(StandardCharsets.UTF_8)))),
                "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER), null), LocalizedDomainException.class);

        assertThat(error).as("accept() must not accept an archive prepare() would reject").isNotNull();
        assertThat(error.errorCode()).isEqualTo("PLUGIN_VALIDATION_PACKAGE_JSON_MISSING");
        assertNoAcceptanceWrites();
    }

    // ---- 夹具 ----

    private DomainBadRequestException prepareBadRequest(String source, byte[] bytes) {
        DomainBadRequestException error = catchThrowableOfType(() -> service().prepare(
                PluginSubmitCommand.multipart(SLUG, "PUBLIC", source, "demo.zip", bytes),
                "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER)), DomainBadRequestException.class);
        assertThat(error).as("%s preflight must fail with a DomainBadRequestException", source).isNotNull();
        return error;
    }

    private LocalizedDomainException prepareAndCatch(String source, byte[] bytes) {
        LocalizedDomainException error = catchThrowableOfType(() -> service().prepare(
                PluginSubmitCommand.multipart(SLUG, "PUBLIC", source, "demo.zip", bytes),
                "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER)), LocalizedDomainException.class);
        assertThat(error).as("%s preflight must fail with a LocalizedDomainException", source).isNotNull();
        return error;
    }

    private void assertNoAcceptanceWrites() {
        verify(plugins, never()).save(any(Plugin.class));
        verify(versions, never()).save(any(PluginVersion.class));
        verify(storage, never()).putObject(anyString(), any(), anyLong(), anyString());
    }

    private PluginSubmitService service() {
        return service(new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L,
                512L * 1024L, 10, 8L * 1024L * 1024L));
    }

    private PluginSubmitService service(ArchiveLimits limits) {
        return new PluginSubmitService(plugins, versions, namespaces,
                mock(NamespaceMemberService.class), npmRegistry, new SafeZipExtractor(),
                new NpmTarballNormalizer(), new PluginMetadataParser(), storage,
                mock(AuditLogService.class), mock(RequestIdAccessor.class), limits,
                new PluginSubmitCapabilityConfig(true, true), GitSourceConfig.disabled(),
                mock(PluginGitPreflight.class), mock(PluginNpmPreflight.class),
                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC));
    }

    private Namespace namespace() {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespace.getSlug()).thenReturn(SLUG);
        when(namespace.getType()).thenReturn(NamespaceType.TEAM);
        when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
        return namespace;
    }

    /** 用真实 zip 字节驱动真实解包器：预检行为本身就是被测对象，不用 mock 替代。 */
    private static byte[] zip(Map<String, byte[]> entries) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new IllegalStateException("failed to build the test archive", e);
        }
        return buffer.toByteArray();
    }
}
