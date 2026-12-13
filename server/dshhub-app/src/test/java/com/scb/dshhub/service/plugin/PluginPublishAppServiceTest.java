package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 发布入口的编排纪律：能不能发、包长什么样、然后交给事务里的受理。
 *
 * <p>落库、写对象、审计不在这一层；这里钉住顺序（权限 → 可见范围 → 头像 → 解析 → 确认项）
 * 与「不通过就不解析」。
 */
class PluginPublishAppServiceTest {

    private final PluginPublishAccessGuard accessGuard = mock(PluginPublishAccessGuard.class);
    private final PluginPackageIntakeService intake = mock(PluginPackageIntakeService.class);
    private final PluginPackageValidator validator =
            new PluginPackageValidator(new com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser());
    private final PluginVersionAcceptService acceptService = mock(PluginVersionAcceptService.class);
    private final PluginPublishAppService service =
            new PluginPublishAppService(accessGuard, intake, validator, acceptService,
                    new com.scb.dshhub.config.PluginBuildProperties(), new com.scb.dshhub.domain.plugin.validation.ArchiveLimits(2000, 209715200L, 8388608L, 524288L, 10, 8388608L));

    private final Namespace namespace = mock(Namespace.class);

    @Test
    void rejectsChangedUpdateTargetBeforeAccepting() {
        when(accessGuard.requireWritableNamespace(eq("team"), eq("author"), any())).thenReturn(namespace);
        when(intake.prepare(any())).thenReturn(prepared(List.of()));
        PluginPublishCommand command = new PluginPublishCommand("team", "zip", "demo.zip", new byte[]{1}, null,
                "PUBLIC", List.of(), null, null, null, PluginPublishCommand.AvatarAction.KEEP, null, "different", "different");
        assertThatThrownBy(() -> service.publish(command, "author", Map.of(), Set.of(), null, null))
                .isInstanceOf(DomainBadRequestException.class);
        verifyNoInteractions(acceptService);
    }

    @Test
    @DisplayName("通过全部闸门后委派受理：可见范围归一化、超管直发标记随命令下传")
    void delegatesToAcceptWithNormalisedVisibility() {
        when(accessGuard.requireWritableNamespace(eq("team"), eq("author"), any())).thenReturn(namespace);
        when(intake.prepare(any())).thenReturn(prepared(List.of()));
        when(acceptService.accept(any(), any(), eq(namespace), eq(PluginVisibility.PUBLIC),
                eq("author"), eq(true), any(), any(), any())).thenReturn(PluginSubmitAccepted.of(9L));

        PluginSubmitAccepted accepted = service.publish(
                command("public", List.of(), PluginPublishCommand.AvatarAction.KEEP, null),
                "author", Map.of(), Set.of("SUPER_ADMIN"), null, null);

        assertThat(accepted.versionId()).isEqualTo(9L);
        ArgumentCaptor<PluginPackageIntakeService.Prepared> captor =
                ArgumentCaptor.forClass(PluginPackageIntakeService.Prepared.class);
        verify(acceptService).accept(captor.capture(), any(), eq(namespace),
                eq(PluginVisibility.PUBLIC), eq("author"), eq(true), eq(null), any(), any());
        assertThat(captor.getValue().packageName()).isEqualTo("dsh-plugin-demo");
    }

    @Test
    @DisplayName("API token 提交不因 SUPER_ADMIN 角色直发，与技能侧资格一致")
    void tokenSubmissionDoesNotAutoPublish() {
        when(accessGuard.requireWritableNamespace(eq("team"), eq("author"), any())).thenReturn(namespace);
        when(intake.prepare(any())).thenReturn(prepared(List.of()));
        when(acceptService.accept(any(), any(), eq(namespace), eq(PluginVisibility.PUBLIC),
                eq("author"), eq(false), any(), any(), any())).thenReturn(PluginSubmitAccepted.of(9L));

        service.publish(command("public", List.of(), PluginPublishCommand.AvatarAction.KEEP, null),
                "author", Map.of(), Set.of("SUPER_ADMIN"), Set.of("skill:submit"), null);

        verify(acceptService).accept(any(), any(), eq(namespace), eq(PluginVisibility.PUBLIC),
                eq("author"), eq(false), eq(Set.of("skill:submit")), any(), any());
    }

    @Test
    @DisplayName("可见范围缺失或非法一律 400，且不解析包")
    void rejectsMissingVisibilityBeforeParsing() {
        when(accessGuard.requireWritableNamespace(eq("team"), eq("author"), any())).thenReturn(namespace);

        assertThatThrownBy(() -> service.publish(
                command(null, List.of(), PluginPublishCommand.AvatarAction.KEEP, null),
                "author", Map.of(), Set.of(), null, null))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("plugin.error.visibilityInvalid");

        verifyNoInteractions(intake);
    }

    @Test
    @DisplayName("头像动作与 uploadId 必须同进同退")
    void rejectsHalfAnAvatarCommand() {
        when(accessGuard.requireWritableNamespace(eq("team"), eq("author"), any())).thenReturn(namespace);

        assertThatThrownBy(() -> service.publish(
                command("PRIVATE", List.of(), PluginPublishCommand.AvatarAction.REPLACE, null),
                "author", Map.of(), Set.of(), null, null))
                .isInstanceOf(DomainBadRequestException.class);

        verifyNoInteractions(intake);
    }

    @Test
    @DisplayName("提示码漏确认一律 400，且不进事务")
    void rejectsUnconfirmedWarnings() {
        when(accessGuard.requireWritableNamespace(eq("team"), eq("author"), any())).thenReturn(namespace);
        when(intake.prepare(any())).thenReturn(prepared(List.of("ENTRY_COUNT_LARGE")));

        assertThatThrownBy(() -> service.publish(
                command("PUBLIC", List.of(), PluginPublishCommand.AvatarAction.KEEP, null),
                "author", Map.of(), Set.of(), null, null))
                .isInstanceOf(DomainBadRequestException.class)
                .hasMessageContaining("error.plugin.publish.precheck.confirmRequired");

        verify(acceptService, never()).accept(any(), any(), any(), any(), any(), any(Boolean.class),
                any(), any(), any());
    }

    @Test
    @DisplayName("提示码确认齐全后放行")
    void acceptsConfirmedWarnings() {
        when(accessGuard.requireWritableNamespace(eq("team"), eq("author"), any())).thenReturn(namespace);
        when(intake.prepare(any())).thenReturn(prepared(List.of("ENTRY_COUNT_LARGE")));
        when(acceptService.accept(any(), any(), any(), eq(PluginVisibility.NAMESPACE_ONLY),
                any(), eq(false), any(), any(), any())).thenReturn(PluginSubmitAccepted.of(11L));

        PluginSubmitAccepted accepted = service.publish(
                command("NAMESPACE_ONLY", List.of("ENTRY_COUNT_LARGE"),
                        PluginPublishCommand.AvatarAction.REPLACE, "upload-1"),
                "author", Map.of(), Set.of("USER"), null, null);

        assertThat(accepted.versionId()).isEqualTo(11L);
        verify(acceptService).accept(any(), any(), any(), eq(PluginVisibility.NAMESPACE_ONLY),
                eq("author"), eq(false), any(), any(), any());
    }

    private PluginPublishCommand command(String visibility,
                                         List<String> confirmed,
                                         PluginPublishCommand.AvatarAction avatarAction,
                                         String avatarUploadId) {
        return new PluginPublishCommand("team", "zip", "p.zip", new byte[]{1, 2, 3}, null,
                visibility, confirmed, null, null, null, avatarAction, avatarUploadId);
    }

    private PluginPackageIntakeService.Prepared prepared(List<String> warnings) {
        byte[] manifest = ("{\"name\":\"dsh-plugin-demo\",\"version\":\"1.0.0\","
                + "\"dsh\":{\"bundle\":{\"patch\":\"./cordis.patch.yml\"}}}").getBytes();
        return new PluginPackageIntakeService.Prepared(PluginSubmitSource.ZIP, PluginSubmitSource.ZIP,
                "dsh-plugin-demo", "1.0.0", new byte[]{1, 2, 3}, "sha",
                List.of(entry("package.json", manifest),
                        entry("cordis.patch.yml",
                                "- insert:\n    - id: demo\n      name: dsh-plugin-demo\n".getBytes())),
                warnings, null, null, null, null, null,
                new PluginPackageIntakeService.Presentation(null, null, null),
                new com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser().parse(manifest));
    }

    private static PackageEntry entry(String path, byte[] bytes) {
        return new PackageEntry(path, bytes, bytes.length, PackageEntries.contentTypeOf(path));
    }
}
