package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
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
import com.scb.dshhub.domain.plugin.source.GitResolvedRef;
import com.scb.dshhub.domain.plugin.source.GitSourceConfig;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitCapabilityConfig;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.infra.plugin.archive.NpmTarballNormalizer;
import com.scb.dshhub.infra.plugin.archive.SafeZipExtractor;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 四来源并发提交同一 {@code name@version}：只能有一条版本行。
 *
 * <p>受理里的读侧检查（{@code checkPackageNameAvailability} +
 * {@code findByPluginIdAndVersion}）不可能跨事务互斥，唯一性的最终裁决只能是
 * {@code uq_plugin_version}。这里用一个原子的坐标集合模拟该索引：并发提交时恰好一个赢家
 * 落库并暂存制品，其余三个都必须收敛到同一条 409 —— 而不是某个来源因为走了不同的代码路径
 * 得到不同错误码，也不可能出现两条 {@code DRAFT} 行让扫描 worker 重复扫描同一份字节。
 */
class PluginFourSourceAcceptanceTest {

    private static final long NAMESPACE_ID = 1L;
    private static final long PLUGIN_ID = 7L;
    private static final String SLUG = "personal";
    private static final String PACKAGE_NAME = "dsh-plugin-demo";
    private static final String VERSION = "1.0.0";
    private static final String SHA512 =
            "c9f0f895fb98ab9159f51fd0297e236d9a0c1b1d6f0b3c39a0b2c3d4e5f60718"
                    + "293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718";

    /** 模拟 {@code uq_plugin_version (plugin_id, version)}：集合写入是原子的，只有一次能成功。 */
    private final Set<String> occupiedCoordinates = ConcurrentHashMap.newKeySet();
    private final AtomicLong idSequence = new AtomicLong(100L);
    private final List<PluginVersion> persisted = new CopyOnWriteArrayList<>();

    private final Clock clock = Clock.fixed(Instant.parse("2026-12-03T08:00:00Z"), ZoneOffset.UTC);

    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private ObjectStorageService storage;
    private AuditLogService auditLogService;
    private PluginSubmitService service;
    private ExecutorService executor;

    @BeforeEach
    void setUp() {
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        storage = mock(ObjectStorageService.class);
        auditLogService = mock(AuditLogService.class);

        Plugin existing = existingPlugin();
        when(plugins.findLockedActiveByPackageName(PACKAGE_NAME)).thenReturn(Optional.of(existing));
        when(plugins.findById(PLUGIN_ID)).thenReturn(Optional.of(existing));
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, VERSION)).thenReturn(Optional.empty());
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> {
            PluginVersion candidate = invocation.getArgument(0);
            if (candidate.getId() == null) {
                String coordinate = candidate.getPluginId() + "@" + candidate.getVersion();
                if (!occupiedCoordinates.add(coordinate)) {
                    throw duplicateVersion();
                }
                ReflectionTestUtils.setField(candidate, "id", idSequence.incrementAndGet());
                persisted.add(candidate);
            }
            return candidate;
        });

        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        Namespace namespace = namespace();
        when(namespaces.findBySlug(SLUG)).thenReturn(Optional.of(namespace));
        NpmRegistryPort npmRegistry = mock(NpmRegistryPort.class);
        when(npmRegistry.supportsPublication()).thenReturn(true);

        service = new PluginSubmitService(plugins, versions, namespaces,
                mock(NamespaceMemberService.class), npmRegistry, new SafeZipExtractor(),
                new NpmTarballNormalizer(), new PluginMetadataParser(), storage, auditLogService,
                mock(RequestIdAccessor.class),
                new ArchiveLimits(2000, 200L * 1024L * 1024L, 8L * 1024L * 1024L, 512L * 1024L, 10,
                        8L * 1024L * 1024L),
                new PluginSubmitCapabilityConfig(true, true),
                GitSourceConfig.from(Map.of(
                        GitSourceConfig.PREFIX + "allowed-hosts", "git.corp",
                        GitSourceConfig.PREFIX + "url-templates", "git.corp=ssh://git@git.corp:2222/{path}")),
                mock(PluginGitPreflight.class), mock(PluginNpmPreflight.class), clock);
        executor = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    @Test
    @DisplayName("four sources racing on one name@version produce exactly one version row")
    void fourSourcesRaceToOneVersionRow() throws Exception {
        List<PluginSubmitCommand> commands = List.of(npmCommand(), gitCommand(),
                uploadCommand("zip"), uploadCommand("folder"));
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> results = new ArrayList<>();
        for (PluginSubmitCommand command : commands) {
            results.add(executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                try {
                    return service.accept(command, "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER), null);
                } catch (RuntimeException failure) {
                    return failure;
                }
            }));
        }
        start.countDown();

        List<Object> outcomes = new ArrayList<>();
        for (Future<Object> result : results) {
            outcomes.add(result.get(10, TimeUnit.SECONDS));
        }

        List<PluginSubmitAccepted> accepted = outcomes.stream()
                .filter(PluginSubmitAccepted.class::isInstance)
                .map(PluginSubmitAccepted.class::cast)
                .toList();
        List<LocalizedDomainException> conflicts = outcomes.stream()
                .filter(LocalizedDomainException.class::isInstance)
                .map(LocalizedDomainException.class::cast)
                .toList();

        assertThat(accepted).as("exactly one submission may win the unique index").hasSize(1);
        assertThat(conflicts).hasSize(3);
        // 四条路径收敛到同一条冲突码与同一个 details 形状：前端只需处理一种 409。
        assertThat(conflicts).allSatisfy(conflict -> {
            assertThat(conflict.errorCode()).isEqualTo("PLUGIN_CONFLICT_VERSION_EXISTS");
            assertThat(conflict.statusCode()).isEqualTo(409);
            assertThat(conflict.details()).containsEntry("packageName", PACKAGE_NAME)
                    .containsEntry("version", VERSION)
                    .containsEntry("existingStatus", "DRAFT")
                    .containsKey("sourceType")
                    // 动作词表由前端单一持有：服务端不再下发 guidance
                    .doesNotContainKey("guidance");
        });
        // 三个失败各自指向自己的来源——同一码、按来源给提示，不会互相覆盖。
        assertThat(conflicts).extracting(conflict -> conflict.details().get("sourceType"))
                .doesNotHaveDuplicates()
                .allSatisfy(source -> assertThat(source).isIn("npm", "git", "zip", "folder"));

        assertThat(occupiedCoordinates).containsExactly(PLUGIN_ID + "@" + VERSION);
        assertThat(persisted).hasSize(1);
        assertThat(persisted.get(0).getStatus().name()).isEqualTo("DRAFT");
        assertThat(persisted.get(0).getStagedTarballKey())
                .isEqualTo("plugin/staging/" + persisted.get(0).getId() + "/package.tgz");
        // 只有赢家暂存字节：输掉的三个不会留下孤儿对象。
        org.mockito.Mockito.verify(storage, org.mockito.Mockito.times(1))
                .putObject(anyString(), any(), anyLong(), anyString());
        org.mockito.Mockito.verify(auditLogService, org.mockito.Mockito.times(1))
                .record(anyString(), anyString(), anyString(), any(), any(), any(), any(), anyString());
    }

    @Test
    @DisplayName("a plugin slug/package-name constraint still maps to the package-name conflict")
    void aPackageNameConstraintMapsToItsOwnCode() {
        when(versions.save(any(PluginVersion.class))).thenThrow(
                new DataIntegrityViolationException("duplicate key value violates unique constraint",
                        new org.hibernate.exception.ConstraintViolationException("duplicate key",
                                new SQLException("duplicate key", "23505"), "uq_plugin_package_name")));

        LocalizedDomainException error = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> service.accept(npmCommand(), "user-1", Map.of(NAMESPACE_ID, NamespaceRole.OWNER), null),
                LocalizedDomainException.class);

        assertThat(error).isNotNull();
        assertThat(error.errorCode()).isEqualTo("PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN");
        assertThat(error.statusCode()).isEqualTo(409);
    }

    // ---- 夹具 ----

    private PluginSubmitCommand npmCommand() {
        return PluginSubmitCommand.json(SLUG, "PUBLIC", "npm", Map.of("packageName", PACKAGE_NAME))
                .withPreparedNpm(new PluginNpmPreflight.Result(PACKAGE_NAME, VERSION,
                        Instant.parse("2026-12-03T07:00:00Z"), "npm-tarball".getBytes(StandardCharsets.UTF_8),
                        SHA512));
    }

    private PluginSubmitCommand gitCommand() {
        return PluginSubmitCommand.json(SLUG, "PUBLIC", "git",
                        Map.of("url", "git@git.corp:team/dsh-plugin-demo.git"))
                .withPreparedGit(new PluginGitPreflight.Result(PACKAGE_NAME, VERSION,
                        new GitResolvedRef("main", "a".repeat(40), Instant.parse("2026-12-03T07:00:00Z")),
                        "git-tarball".getBytes(StandardCharsets.UTF_8), SHA512));
    }

    private PluginSubmitCommand uploadCommand(String source) {
        return PluginSubmitCommand.multipart(SLUG, "PUBLIC", source, "demo.zip", zip(Map.of(
                "package.json", ("{\"name\":\"" + PACKAGE_NAME
                        + "\",\"version\":\"" + VERSION + "\",\"dsh\":{\"bundle\":\"dist/index.js\"}}")
                        .getBytes(StandardCharsets.UTF_8),
                "dist/index.js", "export const a = 1;".getBytes(StandardCharsets.UTF_8))));
    }

    private Plugin existingPlugin() {
        Plugin plugin = new Plugin(NAMESPACE_ID, "dsh-plugin-demo", PACKAGE_NAME, "author-1",
                com.scb.dshhub.domain.plugin.PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", PLUGIN_ID);
        return plugin;
    }

    private Namespace namespace() {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespace.getSlug()).thenReturn(SLUG);
        when(namespace.getType()).thenReturn(NamespaceType.GLOBAL);
        when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
        return namespace;
    }

    private DataIntegrityViolationException duplicateVersion() {
        return new DataIntegrityViolationException("duplicate key value violates unique constraint",
                new org.hibernate.exception.ConstraintViolationException("duplicate key",
                        new SQLException("duplicate key", "23505"), "uq_plugin_version"));
    }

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
