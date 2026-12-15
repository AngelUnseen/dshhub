package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFile;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.security.SecuritySubjectType;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.metrics.DSHHubMetrics;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PluginHardDeleteServiceTest {
    @Mock PluginRepository plugins;
    @Mock PluginVersionRepository versions;
    @Mock PluginFileRepository files;
    @Mock SecurityScanService securityScanService;
    @Mock ReviewTaskRepository reviews;
    @Mock AuditLogService audit;
    @Mock RequestIdAccessor requestId;
    @Mock ObjectStorageService storage;
    @Mock PluginStorageDeletionCompensationService compensation;
    @Mock DSHHubMetrics metrics;

    @Test
    void breaksTheReportReferenceBeforeDeletingReportsAndThePlugin() {
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        PluginVersion version = org.mockito.Mockito.mock(PluginVersion.class);
        when(plugin.getId()).thenReturn(7L);
        when(plugin.getActiveAvatarId()).thenReturn("plugin/icon/demo.png");
        when(version.getId()).thenReturn(11L);
        when(version.getTarballKey()).thenReturn("plugin-packages/11/package.tgz");
        when(versions.findByPluginId(7L)).thenReturn(List.of(version));
        PluginFile file = org.mockito.Mockito.mock(PluginFile.class);
        when(file.getStorageKey()).thenReturn("plugins/11/package.json");
        when(files.findByVersionId(11L)).thenReturn(List.of(file));

        new PluginHardDeleteService(plugins, versions, files, securityScanService, reviews, audit, requestId, storage, compensation, metrics)
                .hardDeletePlugin(plugin, "global", "admin", null, null);

        verify(reviews).deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, 11L);
        // 审计行随版本一起物理删除（与技能侧硬删除同一收尾）。
        verify(securityScanService).hardDeleteByVersionId(11L, SecuritySubjectType.PLUGIN_VERSION);
        verify(plugin).clearLatestVersion();

        InOrder order = inOrder(securityScanService, versions, plugins);
        order.verify(securityScanService).hardDeleteByVersionId(11L, SecuritySubjectType.PLUGIN_VERSION);
        order.verify(versions).flush();
        order.verify(plugins).delete(plugin);
        verify(storage).deleteObjects(org.mockito.ArgumentMatchers.argThat(
                keys -> keys.contains("plugin-packages/11/package.tgz")
                        && keys.contains("plugins/11/package.json")
                        && keys.contains("plugin/icon/demo.png")));
        verify(audit).record(eq("admin"), eq(AuditAction.DELETE_PLUGIN_HARD), eq("PLUGIN"), eq(7L),
                isNull(), isNull(), isNull(), any());
        verify(compensation, never()).recordFailure(any(), any(), any(), anyList(), any());
    }

    @Test
    void storageCleanupFailureIsReportedAsErrorAndMetricInsteadOfFailingTheDelete() {
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        when(plugin.getId()).thenReturn(7L);
        when(plugin.getSlug()).thenReturn("demo-plugin");
        when(plugin.getActiveAvatarId()).thenReturn("plugin/icon/demo.png");
        when(versions.findByPluginId(7L)).thenReturn(List.of());
        org.mockito.Mockito.doThrow(new RuntimeException("s3 down"))
                .when(storage).deleteObjects(org.mockito.ArgumentMatchers.anyList());

        // 事务已提交：清理失败不得回抛，但必须留下 error 日志、失败指标与补偿记录（对齐技能侧）。
        new PluginHardDeleteService(plugins, versions, files, securityScanService, reviews, audit, requestId, storage, compensation, metrics)
                .hardDeletePlugin(plugin, "global", "admin", null, null);

        verify(storage).deleteObjects(org.mockito.ArgumentMatchers.anyList());
        verify(metrics).incrementStorageAccessFailure("plugin.hardDelete.cleanup");
        verify(compensation).recordFailure(
                7L, "global", "demo-plugin", List.of("plugin/icon/demo.png"), "s3 down");
    }

    @Test
    void compensationWriteFailureDoesNotEscapeTheAfterCommitCallback() {
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        when(plugin.getId()).thenReturn(7L);
        when(plugin.getSlug()).thenReturn("demo-plugin");
        when(plugin.getActiveAvatarId()).thenReturn("plugin/icon/demo.png");
        when(versions.findByPluginId(7L)).thenReturn(List.of());
        org.mockito.Mockito.doThrow(new RuntimeException("s3 down"))
                .when(storage).deleteObjects(org.mockito.ArgumentMatchers.anyList());
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
                .when(compensation).recordFailure(any(), any(), any(), anyList(), any());

        // 补偿记录自身失败仍不能回抛：此时业务事务已提交，回抛只会污染调用方。
        new PluginHardDeleteService(plugins, versions, files, securityScanService, reviews, audit, requestId, storage, compensation, metrics)
                .hardDeletePlugin(plugin, "global", "admin", null, null);

        verify(compensation).recordFailure(any(), any(), any(), anyList(), any());
    }
}
