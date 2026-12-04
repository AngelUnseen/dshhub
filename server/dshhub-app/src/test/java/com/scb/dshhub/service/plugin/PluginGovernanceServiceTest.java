package com.scb.dshhub.service.plugin;

import static com.scb.dshhub.service.plugin.PluginGovernanceService.BlacklistAction.BLOCK;
import static com.scb.dshhub.service.plugin.PluginGovernanceService.BlacklistAction.UNBLOCK;
import static com.scb.dshhub.service.plugin.PluginGovernanceService.LifecycleAction.RESTORE;
import static com.scb.dshhub.service.plugin.PluginGovernanceService.VersionAction.YANK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.source.NpmRegistryPort;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.scan.PluginScanWaiverRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import com.scb.dshhub.service.plugin.PluginGovernanceService.Actor;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PluginGovernanceServiceTest {
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final PluginGovernanceService service = new PluginGovernanceService(namespaces, plugins, versions,
            mock(PluginScanReportRepository.class), mock(PluginScanWaiverRepository.class),
            mock(NpmRegistryPort.class), index, audit, mock(RequestIdAccessor.class));
    private final Actor author = new Actor(PluginVisibilityActor.of("author", Set.of(1L), false), false);
    private final Actor admin = new Actor(PluginVisibilityActor.of("admin", Set.of(1L), Set.of(1L), false), false);
    private final Actor root = new Actor(PluginVisibilityActor.of("root", Set.of(), true), true);
    private final AuditRequestContext request = new AuditRequestContext("127.0.0.1", "test");
    private final Plugin plugin = new Plugin(1L, "demo", "dsh-plugin-demo", "author", PluginVisibility.PUBLIC);

    @BeforeEach
    void setUp() {
        Namespace namespace = new Namespace("team", "Team", "owner");
        ReflectionTestUtils.setField(namespace, "id", 1L);
        ReflectionTestUtils.setField(plugin, "id", 2L);
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(plugins.findLockedByNamespaceIdAndSlug(1L, "demo", false)).thenReturn(List.of(plugin));
        when(plugins.findLockedByNamespaceIdAndSlug(1L, "demo", true)).thenReturn(List.of(plugin));
    }

    @Test
    void yankingRollsBackDefaultThenHidesThePluginAndPreventsRestoreWithoutVersions() {
        PluginVersion previous = listed("1.0.0", 3L);
        PluginVersion latest = listed("2.0.0", 4L);
        plugin.markListed(latest.getId());
        when(versions.findListedByPluginIdIn(List.of(2L))).thenAnswer(invocation ->
                Stream.of(latest, previous).filter(PluginVersion::isIndexable).toList());

        assertThat(service.changeVersion("team", "demo", "2.0.0", YANK, "QUALITY", author, request)
                .noInstallableVersions()).isFalse();
        assertThat(plugin.getLatestVersionId()).isEqualTo(previous.getId());

        var result = service.changeVersion("team", "demo", "1.0.0", YANK, "QUALITY", author, request);
        assertThat(result.status()).isEqualTo(PluginStatus.HIDDEN);
        assertThat(result.noInstallableVersions()).isTrue();
        assertThat(plugin.getLatestVersionId()).isNull();

        service.changeVersion("team", "demo", "1.0.0", YANK, "SECURITY", author, request);
        assertThatThrownBy(() -> service.lifecycle("team", "demo", RESTORE, null, admin, request))
                .isInstanceOf(DomainConflictException.class);
        verify(index, times(2)).markDirty();
        verify(audit).record(eq("author"), eq("PLUGIN_VERSION_YANKED"), eq("PLUGIN_VERSION"), eq(3L),
                nullable(String.class), eq("127.0.0.1"), eq("test"),
                eq("{\"reasonCode\":\"QUALITY\",\"noInstallableVersions\":true}"));
    }

    @Test
    void onlySuperAdminCanBlacklistAndUnblockingDoesNotRestoreListing() {
        plugin.markListed(3L);
        assertThatThrownBy(() -> service.blacklist("team", "demo", BLOCK, "security issue", admin, request))
                .isInstanceOf(PluginApiException.class);
        assertThat(service.blacklist("team", "demo", BLOCK, "security issue", root, request).status())
                .isEqualTo(PluginStatus.BLOCKED);
        assertThat(plugin.getBlockedAt()).isNotNull();
        assertThat(service.blacklist("team", "demo", UNBLOCK, "issue cleared", root, request).status())
                .isEqualTo(PluginStatus.HIDDEN);
        assertThat(plugin.getBlockedAt()).isNull();
        verify(index, times(2)).markDirty();
    }

    @Test
    void blacklistedNameRemainsBlockedAcrossRemovalAndReleaseUntilExplicitUnblock() {
        service.blacklist("team", "demo", BLOCK, "security issue", root, request);
        service.remove("team", "demo", "retired package", admin, request);
        assertThatThrownBy(() -> service.releaseName("team", "demo", "retired package", admin, request))
                .isInstanceOf(PluginApiException.class);
        var released = service.releaseName("team", "demo", "retired package", root, request);
        assertThat(released.releasedAt()).isNotNull();
        assertThat(plugin.getBlockedAt()).isNotNull();
        service.blacklist("team", "demo", UNBLOCK, "issue cleared", root, request);
        assertThat(plugin.getBlockedAt()).isNull();
        assertThat(plugin.getStatus()).isEqualTo(PluginStatus.REMOVED);
        assertThat(plugin.getNameReleasedAt()).isEqualTo(released.releasedAt());
        verify(index, times(4)).markDirty();
        verify(audit).record(eq("root"), eq("PLUGIN_NAME_RELEASED"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"), anyString());
    }

    @Test
    void setHiddenIsOrthogonalToStatusAndRequiresManagePermission() {
        plugin.markListed(3L);
        PluginStatus before = plugin.getStatus();

        assertThatThrownBy(() -> service.setHidden("team", "demo", true, author, request))
                .isInstanceOf(PluginApiException.class);
        assertThat(plugin.isHidden()).isFalse();

        service.setHidden("team", "demo", true, admin, request);
        assertThat(plugin.isHidden()).isTrue();
        assertThat(plugin.getStatus()).isEqualTo(before);
        assertThat(plugin.getHiddenBy()).isEqualTo("admin");
        assertThat(plugin.getHiddenAt()).isNotNull();
        verify(audit).record(eq("admin"), eq("PLUGIN_SET_HIDDEN"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"),
                eq("{\"hidden\":true}"));

        service.setHidden("team", "demo", false, admin, request);
        assertThat(plugin.isHidden()).isFalse();
        assertThat(plugin.getHiddenAt()).isNull();
        assertThat(plugin.getHiddenBy()).isNull();
        assertThat(plugin.getStatus()).isEqualTo(before);
        verify(index, times(2)).markDirty();
    }

    @Test
    void onlySuperAdminCanTransferOwnerAndCreatedByStaysIntact() {
        assertThatThrownBy(() -> service.transferOwner("team", "demo", "new-owner", admin, request))
                .isInstanceOf(PluginApiException.class);
        assertThatThrownBy(() -> service.transferOwner("team", "demo", "   ", root, request))
                .isInstanceOf(DomainBadRequestException.class);

        service.transferOwner("team", "demo", "  new-owner  ", root, request);
        assertThat(plugin.getOwnerId()).isEqualTo("new-owner");
        assertThat(plugin.getCreatedBy()).isEqualTo("author");
        verify(audit).record(eq("root"), eq("PLUGIN_OWNER_TRANSFERRED"), eq("PLUGIN"), eq(2L),
                nullable(String.class), eq("127.0.0.1"), eq("test"),
                eq("{\"previousOwnerId\":\"author\",\"ownerId\":\"new-owner\"}"));
    }

    private PluginVersion listed(String number, long id) {
        PluginVersion version = new PluginVersion(2L, number, PluginSourceType.NPM, PluginSubmitSource.NPM, "author");
        ReflectionTestUtils.setField(version, "id", id);
        version.attachScanReport(id + 10, PluginScanVerdict.CLEAR);
        version.markListed(id);
        when(versions.findByPluginIdAndVersion(2L, number)).thenReturn(Optional.of(version));
        return version;
    }
}
