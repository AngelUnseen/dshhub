package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.cache.PluginStagedFileIndexCache;
import com.scb.dshhub.config.PluginStagedFileProperties;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.plugin.validation.PluginPublishProperties;
import com.scb.dshhub.domain.plugin.validation.StagedEntryBytes;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.dto.ReviewSkillDetailResponse.Presentation;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import com.scb.dshhub.storage.ObjectStorageService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * T12 的安全回归补充（S5 / S7 服务层缺口 / S11）：
 *
 * <ul>
 *   <li><b>S5</b>：8 条路径穿越参数化——穿越参数全部 400/404，绝不 200；</li>
 *   <li><b>S7 服务层缺口</b>：文本读取不再按旧的 512 KiB 预览上限拒绝，预览大小与前端 256 KiB
 *       统一口径；清单超限 400 整次拒绝（不返回半份清单）；</li>
 *   <li><b>S11</b>：410 路径对 {@code NpmRegistryPort} 调用为 0——由构造约束 +
 *       反射双重保证（服务类不持有任何 registry 依赖）。</li>
 * </ul>
 *
 * <p>全部入口以版本 ID 为键：暂存键、摘要与可读性都来自 {@code plugin_version}。
 */
class ReviewPluginDetailAppServiceSecurityTest {

    private static final Long VERSION_ID = 12L;
    private static final Long PLUGIN_ID = 14L;
    private static final Long NAMESPACE_ID = 13L;
    private static final String VERSION_KEY = "plugin/staging/12/package.tgz";
    private static final String PATH = "README.md";
    private static final byte[] ARCHIVE = "staged archive".getBytes(StandardCharsets.UTF_8);
    private static final byte[] TEXT = "review text".getBytes(StandardCharsets.UTF_8);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    private static final PluginPublishProperties LIMITS = new PluginPublishProperties(500, 1000, 10_000);
    private static final String ADMIN_ID = "admin";
    private static final Map<Long, NamespaceRole> ADMIN_ROLES = Map.of(NAMESPACE_ID, NamespaceRole.ADMIN);

    private final ReviewTaskRepository reviewTasks = mock(ReviewTaskRepository.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final ReviewPermissionChecker reviewPermissions = mock(ReviewPermissionChecker.class);
    private final RbacService rbac = mock(RbacService.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginVersion version = mock(PluginVersion.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final PluginStoredFileReader storedFiles = mock(PluginStoredFileReader.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final StagedFileEntry entry =
            new StagedFileEntry(PATH, TEXT.length, false, false, 21L, sha256(TEXT), "text/plain");
    private ReviewPluginDetailAppService service;

    @BeforeEach
    void setUp() {
        var properties = new PluginStagedFileProperties(true, Duration.ofSeconds(5),
                Duration.ofSeconds(5), Duration.ofMinutes(5), 16);
        PluginRepository plugins = mock(PluginRepository.class);
        var plugin = mock(Plugin.class);
        when(plugins.findById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        service = new ReviewPluginDetailAppService(versions,
                mock(com.scb.dshhub.domain.plugin.PluginFileRepository.class), reviewTasks, plugins,
                namespaces, reviewPermissions, rbac, storage, storedFiles,
                properties, LIMITS,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                meters, CLOCK, mock(SecurityAuditRepository.class),
                mock(com.scb.dshhub.domain.plugin.index.PluginIconStorePort.class),
                new com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder("https://hub.example", "/"));
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getPluginId()).thenReturn(PLUGIN_ID);
        when(version.getCreatedBy()).thenReturn("author");
        when(version.getTarballKey()).thenReturn(VERSION_KEY);
        when(version.getSha512()).thenReturn(sha512(ARCHIVE));
        when(storage.exists(VERSION_KEY)).thenReturn(true);
        when(storedFiles.listing(eq(version), eq(LIMITS))).thenReturn(Optional.of(new StagedFileListing(
                VERSION_ID, sha512(ARCHIVE), CLOCK.instant(), 1, TEXT.length, LIMITS, List.of(entry))));
        when(storedFiles.read(eq(version), eq(entry), eq(LIMITS)))
                .thenReturn(new StagedEntryBytes(PATH, TEXT, "text/plain", false));
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    // ------------------------------------------------------------------
    // S5：8 条路径穿越参数化，全部 400/404，绝不 200
    // ------------------------------------------------------------------

    @ParameterizedTest(name = "path={0} -> {1}")
    @MethodSource("traversalCases")
    @DisplayName("S5: path traversal payloads are rejected with 400/404 on content and download")
    void traversalPayloadsNeverSucceed(String path, int expectedStatus) {
        var contentFailure = assertThrows(LocalizedDomainException.class,
                () -> service.readVersionText(VERSION_ID, path, ADMIN_ID, ADMIN_ROLES));
        var downloadFailure = assertThrows(LocalizedDomainException.class,
                () -> service.openVersionDownload(VERSION_ID, path, ADMIN_ID, ADMIN_ROLES));

        assertThat(contentFailure.statusCode()).isEqualTo(expectedStatus);
        assertThat(downloadFailure.statusCode()).isEqualTo(expectedStatus);
        assertThat(contentFailure.statusCode()).isIn(400, 404);
        assertThat(downloadFailure.statusCode()).isIn(400, 404);
    }

    private static Stream<org.junit.jupiter.params.provider.Arguments> traversalCases() {
        return Stream.of(
                // 语法层 400（§7.6.1：`..` 段、绝对路径、盘符、反斜杠、NUL、编码残留）
                org.junit.jupiter.params.provider.Arguments.of("../../etc/passwd", 400),
                org.junit.jupiter.params.provider.Arguments.of("/etc/passwd", 400),
                org.junit.jupiter.params.provider.Arguments.of("C:\\Windows\\win.ini", 400),
                org.junit.jupiter.params.provider.Arguments.of("a\\b", 400),
                org.junit.jupiter.params.provider.Arguments.of("a%00b", 400),
                org.junit.jupiter.params.provider.Arguments.of("%2e%2e%2fpackage.json", 400),
                org.junit.jupiter.params.provider.Arguments.of("%252e%252e%252fpackage.json", 400),
                // 语法合法但白名单逐字节未命中（大小写敏感，不 case-folding）→ 404
                org.junit.jupiter.params.provider.Arguments.of("Package.json", 404));
    }

    // ------------------------------------------------------------------
    // S7 服务层缺口：文本预览上限 + 清单超限 400 整次拒绝
    // ------------------------------------------------------------------

    @Test
    @DisplayName("与技能侧一致：文本读取不再按旧的 512 KiB 预览上限拒绝，预览大小由前端 256 KiB 统一限制")
    void textAboveLegacyPreviewLimitIsStillReadable() {
        var oversized = new StagedFileEntry(PATH, 513, false, false, 22L, sha256(TEXT), "text/plain");
        when(storedFiles.listing(eq(version), eq(LIMITS))).thenReturn(Optional.of(new StagedFileListing(
                VERSION_ID, sha512(ARCHIVE), CLOCK.instant(), 1, 513, LIMITS, List.of(oversized))));
        when(storedFiles.read(eq(version), eq(oversized), eq(LIMITS)))
                .thenReturn(new StagedEntryBytes(PATH, TEXT, "text/plain", false));

        var payload = service.readVersionText(VERSION_ID, PATH, ADMIN_ID, ADMIN_ROLES);

        assertThat(payload.bytes()).isEqualTo(TEXT);
        verify(storedFiles).read(eq(version), eq(oversized), eq(LIMITS));
        // 同一条目走下载端点同样可用（≤ 单文件上限 1000 字节）。
        var download = service.openVersionDownload(VERSION_ID, PATH, ADMIN_ID, ADMIN_ROLES);
        assertThat(download.bytes()).isEqualTo(TEXT);
    }

    @Test
    @DisplayName("S7: listing limit violations reject the whole browse with 400 and no partial listing")
    void archiveLimitViolationsRejectTheWholeBrowse() {
        when(storedFiles.listing(eq(version), eq(LIMITS)))
                .thenThrow(new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded",
                        "PLUGIN_ARCHIVE_LIMIT_EXCEEDED", Map.of()));

        var failure = assertThrows(LocalizedDomainException.class,
                () -> service.listVersion(VERSION_ID, ADMIN_ID, ADMIN_ROLES));

        // 归档清单超限属于输入非法（不是“无法处理”），随 422 桶拆分归到 400
        assertThat(failure.statusCode()).isEqualTo(400);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_ARCHIVE_LIMIT_EXCEEDED");
        verify(storedFiles).listing(eq(version), eq(LIMITS));
    }

    // ------------------------------------------------------------------
    // S11：410 路径对 NpmRegistryPort 调用为 0（不回退私服/上游）
    // ------------------------------------------------------------------

    @ParameterizedTest
    @CsvSource({"true", "false"})
    @DisplayName("S11: purged staged packages return 410 and the service holds no registry dependency")
    void purgedVersionNeverFallsBackToTheNpmRegistry(boolean dropKey) {
        when(version.getTarballKey()).thenReturn(dropKey ? null : VERSION_KEY);
        if (!dropKey) {
            when(storage.exists(VERSION_KEY)).thenReturn(false);
        }

        var failure = assertThrows(LocalizedDomainException.class,
                () -> service.listVersion(VERSION_ID, ADMIN_ID, ADMIN_ROLES));

        assertThat(failure.statusCode()).isEqualTo(410);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_FILE_PACKAGE_PURGED");
        verifyNoInteractions(storedFiles);
        // 结构性保证：服务与缓存的字段里不存在任何 NpmRegistryPort（或其实现）依赖，
        // "410 后回退私服/上游"在类型上不可能发生。
        assertThat(fieldsAssignableTo(com.scb.dshhub.domain.plugin.source.NpmRegistryPort.class,
                ReviewPluginDetailAppService.class, PluginStagedFileIndexCache.class)).isEmpty();
    }

    private static List<String> fieldsAssignableTo(Class<?> type, Class<?>... holders) {
        var names = new java.util.ArrayList<String>();
        for (Class<?> holder : holders) {
            for (Class<?> current = holder; current != null; current = current.getSuperclass()) {
                for (java.lang.reflect.Field field : current.getDeclaredFields()) {
                    if (type.isAssignableFrom(field.getType())) {
                        names.add(holder.getSimpleName() + "." + field.getName());
                    }
                }
            }
        }
        return names;
    }

    // ------------------------------------------------------------------
    // S9 服务层：篡改 → 409 + result=mismatch 告警度量，且不读任何文本
    // ------------------------------------------------------------------

    @Test
    @DisplayName("S9: tampered stored file bytes are rejected 409 with a mismatch alarm before reading text")
    void tamperedBytesAreRejectedBeforeReadingText() {
        when(storedFiles.read(eq(version), any(), eq(LIMITS)))
                .thenThrow(new DomainConflictException("plugin.error.stagedPackageMismatch",
                        "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH", Map.of()));

        var failure = assertThrows(LocalizedDomainException.class,
                () -> service.readVersionText(VERSION_ID, PATH, ADMIN_ID, ADMIN_ROLES));

        assertThat(failure.statusCode()).isEqualTo(409);
        assertThat(failure.errorCode()).isEqualTo("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH");
        assertThat(meters.find("dshhub.plugin.staged_file").tag("result", "mismatch").counter().count())
                .isEqualTo(1);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }

    private static String sha512(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new AssertionError(failure);
        }
    }
}
