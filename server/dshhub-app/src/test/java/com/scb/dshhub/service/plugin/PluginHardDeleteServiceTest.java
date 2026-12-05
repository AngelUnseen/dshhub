package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSubmitRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PluginHardDeleteServiceTest {
    @Mock PluginRepository plugins;
    @Mock PluginVersionRepository versions;
    @Mock PluginSubmitRepository submissions;
    @Mock ReviewTaskRepository reviews;
    @Mock AuditLogService audit;
    @Mock RequestIdAccessor requestId;
    @Mock ObjectStorageService storage;

    @Test
    void detachesReportsAndLatestBeforeDeletingSubmissionsAndPlugin() {
        Plugin plugin = org.mockito.Mockito.mock(Plugin.class);
        PluginVersion version = org.mockito.Mockito.mock(PluginVersion.class);
        when(plugin.getId()).thenReturn(7L);
        when(version.getId()).thenReturn(11L);
        when(versions.findByPluginId(7L)).thenReturn(List.of(version));
        when(submissions.findByPluginId(7L)).thenReturn(List.of());

        new PluginHardDeleteService(plugins, versions, submissions, reviews, audit, requestId, storage)
                .hardDeletePlugin(plugin, "global", "admin", null, null);

        verify(reviews).deleteBySubjectTypeAndSubjectVersionId(ReviewSubjectType.PLUGIN_VERSION, 11L);
        verify(version).detachScanReport();
        verify(plugin).clearLatestVersion();
        var order = inOrder(versions, plugins, submissions);
        order.verify(versions).flush();
        order.verify(plugins).flush();
        order.verify(submissions).deleteByPluginId(7L);
        order.verify(plugins).delete(plugin);
        verify(audit).record(org.mockito.ArgumentMatchers.eq("admin"),
                org.mockito.ArgumentMatchers.eq("DELETE_PLUGIN"),
                org.mockito.ArgumentMatchers.eq("PLUGIN"), org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.any());
    }
}
