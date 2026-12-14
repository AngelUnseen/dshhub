package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 重新发布必须走「与首次发布同一条」流水线。
 *
 * <p>与技能侧 {@code SkillPublishService#rereleasePublishedVersion} 同构：
 * <ol>
 *   <li>内容从 {@code plugin_file} 行逐文件读回，<b>不</b>从整包 tarball 解包；</li>
 *   <li>只改写 {@code package.json} 的 {@code version}，其余文件原样；</li>
 *   <li>交给 {@link PluginPackageIntakeService} 与 {@link PluginVersionAcceptService}——
 *       即 {@code POST /publish} 那条路径，校验、警告确认、状态机、扫描不再各写一份。</li>
 * </ol>
 */
class PluginRereleaseAppServiceTest {

    private static final long NAMESPACE_ID = 1L;
    private static final long PLUGIN_ID = 31L;
    private static final long SOURCE_VERSION_ID = 41L;
    private static final long NEW_VERSION_ID = 77L;

    private static final String MANIFEST_PATH = "package.json";
    private static final String MANIFEST = "{\"name\":\"dsh-plugin-demo\",\"version\":\"1.0.0\","
            + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}";

    private final AuditRequestContext auditContext = new AuditRequestContext("10.0.0.7", "JUnit");

    private PluginGovernanceService governance;
    private PluginVersionRepository versions;
    private PluginFileRepository files;
    private NamespaceRepository namespaces;
    private ObjectStorageService storage;
    private PluginPackageIntakeService intake;
    private PluginVersionAcceptService acceptService;
    private PluginPackageValidator validator;
    private AuditLogService auditLogService;
    private PluginMetadataParser parser;
    private PluginMetadata metadata;
    private Plugin plugin;
    private PluginVersion sourceVersion;
    private PluginVersion newVersion;
    private PluginRereleaseAppService service;

    @BeforeEach
    void setUp() {
        governance = mock(PluginGovernanceService.class);
        versions = mock(PluginVersionRepository.class);
        files = mock(PluginFileRepository.class);
        namespaces = mock(NamespaceRepository.class);
        storage = mock(ObjectStorageService.class);
        intake = mock(PluginPackageIntakeService.class);
        acceptService = mock(PluginVersionAcceptService.class);
        auditLogService = mock(AuditLogService.class);
        parser = new PluginMetadataParser();
        validator = new PluginPackageValidator(parser);
        metadata = parser.parse(MANIFEST.getBytes(StandardCharsets.UTF_8));

        Namespace namespace = mock(Namespace.class);
        when(namespace.getSlug()).thenReturn("team");
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));

        when(files.findByVersionId(SOURCE_VERSION_ID)).thenReturn(List.of(
                file(MANIFEST_PATH, MANIFEST),
                file("cordis.patch.yml", "- remove: demo\n")));
        when(storage.getObject("plugins/41/package.json"))
                .thenAnswer(invocation -> stream(MANIFEST));
        when(storage.getObject("plugins/41/cordis.patch.yml"))
                .thenAnswer(invocation -> stream("- remove: demo\n"));

        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "1.0.1")).thenReturn(Optional.empty());
        when(acceptService.accept(any(), any(), any(), any(), anyString(), eq(false), any(), any()))
                .thenReturn(PluginSubmitAccepted.of(NEW_VERSION_ID, PluginVersionStatus.PENDING_REVIEW));

        plugin = plugin();
        sourceVersion = publishedVersion(SOURCE_VERSION_ID, "1.0.0", PluginSubmitSource.ZIP);
        newVersion = PluginVersion.newSubmission(PLUGIN_ID, "1.0.1", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "user-1");
        ReflectionTestUtils.setField(newVersion, "id", NEW_VERSION_ID);
        newVersion.setStatus(PluginVersionStatus.PENDING_REVIEW);
        when(versions.findById(NEW_VERSION_ID)).thenReturn(Optional.of(newVersion));

        service = new PluginRereleaseAppService(governance, versions, files, namespaces, storage,
                intake, acceptService, validator, new ObjectMapper(), auditLogService,
                mock(RequestIdAccessor.class),
                new com.scb.dshhub.infra.plugin.archive.TarGzPackageReader(), new com.scb.dshhub.domain.plugin.validation.ArchiveLimits(2000, 209715200L, 8388608L, 524288L, 10, 8388608L));
    }

    @Test
    @DisplayName("内容来自 plugin_file 行：只改清单版本，其余文件按原样交给受理流水线")
    void rebuildsFromFileRowsAndRewritesOnlyTheManifestVersion() {
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                prepared(PluginSubmitSource.ZIP, List.of()));

        PluginVersion rereleased = service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PackageEntry>> entries = ArgumentCaptor.forClass(List.class);
        verify(intake).prepare(entries.capture(), eq(PluginSubmitSource.ZIP),
                eq(PluginSubmitSource.ZIP));

        List<PackageEntry> rebuilt = entries.getAllValues().get(0);
        assertThat(rebuilt).extracting(PackageEntry::path)
                .containsExactly("cordis.patch.yml", "package.json");
        String manifest = new String(rebuilt.get(1).content(), StandardCharsets.UTF_8);
        assertThat(manifest).contains("\"version\":\"1.0.1\"")
                .contains("\"name\":\"dsh-plugin-demo\"")
                .contains("\"dsh\"");
        assertThat(new String(rebuilt.get(0).content(), StandardCharsets.UTF_8))
                .isEqualTo("- remove: demo\n");
        assertThat(rereleased.getId()).isEqualTo(NEW_VERSION_ID);
    }

    @Test
    @DisplayName("重发把内容交给与首次发布同一条受理流水线，而不是自己建版本写制品")
    void delegatesToTheSharedAcceptancePipeline() {
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                prepared(PluginSubmitSource.GIT, List.of()));

        service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext);

        verify(acceptService).accept(any(), any(), any(), eq(PluginVisibility.PUBLIC),
                eq("user-1"), eq(false), eq(null), eq(auditContext));
    }

    @Test
    @DisplayName("submissionSource 继承源版本：源是 GIT 时重发仍记 GIT")
    void inheritsTheSubmissionSourceFromTheSourceVersion() {
        PluginVersion gitSource = publishedVersion(SOURCE_VERSION_ID, "1.0.0", PluginSubmitSource.GIT);
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                prepared(PluginSubmitSource.GIT, List.of()));

        service.rerelease(plugin, gitSource, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext);

        verify(intake).prepare(any(), eq(PluginSubmitSource.ZIP), eq(PluginSubmitSource.GIT));
    }

    @Test
    @DisplayName("展示三项继承源版本快照，而不是插件当前标题")
    void inheritsPresentationFromTheSourceSnapshot() {
        sourceVersion.setParsedMetadataJson(
                "{\"displayNameOverride\":\"演示插件\",\"shortDescriptionOverride\":\"一句话\"}");
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                prepared(PluginSubmitSource.ZIP, List.of()));

        service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext);

        ArgumentCaptor<PluginPublishCommand> command = ArgumentCaptor.forClass(PluginPublishCommand.class);
        verify(acceptService).accept(any(), command.capture(), any(), any(), anyString(), eq(false),
                any(), any());
        assertThat(command.getValue().displayName()).isEqualTo("演示插件");
        assertThat(command.getValue().shortDescription()).isEqualTo("一句话");
        assertThat(command.getValue().overview()).isNull();
        assertThat(command.getValue().sourceType()).isEqualTo("zip");
    }

    @Test
    @DisplayName("快照里超长的展示字段被丢弃，而不是让重发整单失败")
    void dropsOverlongPresentationValuesInsteadOfFailing() {
        sourceVersion.setParsedMetadataJson("{\"displayNameOverride\":\""
                + "名".repeat(PluginMetadata.MAX_DISPLAY_NAME_LENGTH + 1) + "\","
                + "\"shortDescriptionOverride\":\"一句话\"}");
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                prepared(PluginSubmitSource.ZIP, List.of()));

        service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext);

        ArgumentCaptor<PluginPublishCommand> command = ArgumentCaptor.forClass(PluginPublishCommand.class);
        verify(acceptService).accept(any(), command.capture(), any(), any(), anyString(), eq(false),
                any(), any());
        assertThat(command.getValue().displayName()).isNull();
        assertThat(command.getValue().shortDescription()).isEqualTo("一句话");
    }

    @Test
    @DisplayName("警告未确认：与发布接口同一个 400，受理不被调用")
    void unconfirmedWarningsStopBeforeAcceptance() {
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                prepared(PluginSubmitSource.ZIP, List.of("ENTRY_COUNT_LARGE")));

        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.plugin.publish.precheck.confirmRequired");

        verifyNoInteractions(acceptService);
    }

    @Test
    @DisplayName("确认过的警告放行")
    void confirmedWarningsPass() {
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                prepared(PluginSubmitSource.ZIP, List.of("ENTRY_COUNT_LARGE")));

        PluginVersion rereleased = service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), true, auditContext);

        assertThat(rereleased.getId()).isEqualTo(NEW_VERSION_ID);
        verify(acceptService).accept(any(), any(), any(), any(), anyString(), eq(false), any(), any());
    }

    @Test
    @DisplayName("重建后的包仍走内容校验：不合规直接 400")
    void rebuiltPackageIsValidatedAgain() {
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                new PluginPackageIntakeService.Prepared(PluginSubmitSource.ZIP, PluginSubmitSource.ZIP,
                        "dsh-plugin-demo", "1.0.1", new byte[]{1}, "sha",
                        List.of(entry(MANIFEST_PATH, MANIFEST)), List.of(), null, null, null, null,
                        null, new PluginPackageIntakeService.Presentation(null, null, null), metadata));
        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.plugin.publish.package.invalid");

        verifyNoInteractions(acceptService);
    }

    @Test
    @DisplayName("审计指向新版本，不是模板版本")
    void theAuditTargetsTheNewVersion() {
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                prepared(PluginSubmitSource.ZIP, List.of()));

        service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext);

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(auditLogService).record(eq("user-1"), eq(AuditAction.RERELEASE_PLUGIN_VERSION), eq("PLUGIN_VERSION"),
                eq(NEW_VERSION_ID), any(), eq("10.0.0.7"), eq("JUnit"), detail.capture());
        assertThat(detail.getValue())
                .contains("\"sourceVersion\":\"1.0.0\"")
                .contains("\"targetVersion\":\"1.0.1\"")
                .contains("\"sourceVersionId\":41");
    }

    @Test
    @DisplayName("changelog 跟随源版本")
    void rereleaseInheritsTheSourceChangelog() {
        sourceVersion.setChangelog("修复安装脚本");
        when(intake.prepare(any(), any(), any())).thenAnswer(invocation ->
                prepared(PluginSubmitSource.ZIP, List.of()));

        PluginVersion rereleased = service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext);

        assertThat(rereleased.getChangelog()).isEqualTo("修复安装脚本");
        verify(versions).save(rereleased);
    }

    // ---- 拒绝路径：都在读文件之前 ----

    @Test
    @DisplayName("未上架的源版本不能重发")
    void aDraftTemplateIsRejected() {
        PluginVersion draft = PluginVersion.newSubmission(PLUGIN_ID, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, "user-1");
        ReflectionTestUtils.setField(draft, "id", SOURCE_VERSION_ID);

        assertThatThrownBy(() -> service.rerelease(plugin, draft, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.versionNotPublished");

        verifyNoInteractions(files, intake, acceptService);
    }

    @Test
    @DisplayName("不需要代发的来源（npm/git）没有「再发一次」这回事")
    void aSourceWithoutPublicationIsRejected() {
        PluginVersion npmSource = publishedVersion(SOURCE_VERSION_ID, "1.0.0", PluginSubmitSource.NPM);

        assertThatThrownBy(() -> service.rerelease(plugin, npmSource, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.rereleaseUnsupportedSource");

        verifyNoInteractions(files, intake, acceptService);
    }

    @Test
    @DisplayName("已归档插件不再产生新版本")
    void anArchivedPluginIsRejected() {
        plugin.archive("user-1");

        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext))
                .isInstanceOf(DomainConflictException.class)
                .hasMessageContaining("PLUGIN_STATUS_CONFLICT");

        verifyNoInteractions(files, intake, acceptService);
    }

    @Test
    @DisplayName("目标版本必须对该插件是新的")
    void anExistingTargetVersionIsRejected() {
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "1.0.1"))
                .thenReturn(Optional.of(publishedVersion(90L, "1.0.1", PluginSubmitSource.ZIP)));

        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.versionExists");

        verifyNoInteractions(files, intake, acceptService);
    }

    @Test
    @DisplayName("复用模板版本号在读文件之前就被拒绝")
    void theSameVersionNumberIsRejected() {
        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.0", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.versionExists");

        verifyNoInteractions(files);
    }

    @Test
    @DisplayName("空白目标版本是普通 400")
    void aBlankTargetVersionIsRejected() {
        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "  ", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.badRequest");
    }

    @Test
    @DisplayName("成员文件已清理：冲突，不产生半成品版本")
    void aPurgedTemplateIsAConflict() {
        when(files.findByVersionId(SOURCE_VERSION_ID)).thenReturn(List.of());

        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "user-1",
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), false, auditContext))
                .isInstanceOf(DomainConflictException.class)
                .hasMessageContaining("plugin.error.stagedPackagePurged");

        verifyNoInteractions(intake, acceptService);
    }

    @Test
    @DisplayName("没有生命周期权限的调用方到不了库与对象存储")
    void aForbiddenActorIsRejectedByGovernance() {
        org.mockito.Mockito.doThrow(new com.scb.dshhub.domain.shared.exception.DomainForbiddenException(
                        "plugin.error.noPermission"))
                .when(governance).assertCanManageLifecycle(eq(plugin), eq("intruder"), any());

        assertThatThrownBy(() -> service.rerelease(plugin, sourceVersion, "1.0.1", "intruder",
                Map.of(NAMESPACE_ID, NamespaceRole.MEMBER), false, auditContext))
                .isInstanceOf(com.scb.dshhub.domain.shared.exception.DomainForbiddenException.class);

        verifyNoInteractions(files, intake, acceptService);
    }

    // ---- 夹具 ----

    private PluginPackageIntakeService.Prepared prepared(PluginSubmitSource submissionSource,
                                                         List<String> warnings) {
        return new PluginPackageIntakeService.Prepared(PluginSubmitSource.ZIP, submissionSource,
                "dsh-plugin-demo", "1.0.1", new byte[]{1}, "sha",
                List.of(entry(MANIFEST_PATH, MANIFEST), entry("cordis.patch.yml", "- remove: demo\n")),
                warnings,
                null, null, null, null, null,
                new PluginPackageIntakeService.Presentation(null, null, null), metadata);
    }

    private static PackageEntry entry(String path, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        return new PackageEntry(path, bytes, bytes.length, "application/json");
    }

    private static PluginFile file(String path, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        return new PluginFile(SOURCE_VERSION_ID, path, (long) bytes.length, "application/json", null,
                "plugins/41/" + path);
    }

    private static ByteArrayInputStream stream(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    private Plugin plugin() {
        Plugin row = new Plugin(NAMESPACE_ID, "dsh-plugin-demo", "dsh-plugin-demo", "author-1",
                PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(row, "id", PLUGIN_ID);
        return row;
    }

    private PluginVersion publishedVersion(long id, String version, PluginSubmitSource source) {
        PluginVersion row = PluginVersion.newSubmission(PLUGIN_ID, version, PluginSourceType.NPM,
                source, "author-1");
        ReflectionTestUtils.setField(row, "id", id);
        row.setStatus(PluginVersionStatus.UPLOADED);
        if (source.requiresPublication()) {
            row.queueInternalPublication();
        }
        row.markPublished(Instant.ofEpochSecond(1_700_000_000L));
        return row;
    }
}
