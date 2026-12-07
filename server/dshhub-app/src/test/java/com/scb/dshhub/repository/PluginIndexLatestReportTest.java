package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.scb.dshhub.domain.label.*;
import com.scb.dshhub.domain.namespace.*;
import com.scb.dshhub.domain.plugin.*;
import com.scb.dshhub.domain.plugin.scan.*;
import com.scb.dshhub.service.plugin.*;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;

class PluginIndexLatestReportTest {
    private final EntityManager em = mock(EntityManager.class);
    private final PluginScanReportRepository reports = mock(PluginScanReportRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final Plugin plugin = mock(Plugin.class);
    private final PluginVersion current = mock(PluginVersion.class);
    private final PluginVersion old = mock(PluginVersion.class);
    private PluginIndexQueryRepository query;
    @BeforeEach @SuppressWarnings("unchecked")
    void setup() {
        TypedQuery<Plugin> candidates = mock(TypedQuery.class);
        when(em.createQuery(eq(PluginIndexQueryRepository.INDEXABLE_PLUGIN_JPQL), eq(Plugin.class))).thenReturn(candidates);
        when(candidates.setMaxResults(anyInt())).thenReturn(candidates);
        when(candidates.getResultList()).thenReturn(List.of(plugin));
        when(plugin.getId()).thenReturn(1L); when(plugin.getNamespaceId()).thenReturn(10L);
        when(plugin.getPackageName()).thenReturn("pkg"); when(plugin.getOwnerId()).thenReturn("owner");
        when(plugin.getVisibility()).thenReturn(PluginVisibility.PUBLIC); when(plugin.getLatestVersionId()).thenReturn(2L);
        Namespace ns = mock(Namespace.class); when(ns.getId()).thenReturn(10L); when(ns.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
        when(ns.getSlug()).thenReturn("team"); when(ns.getDisplayName()).thenReturn("Team");
        when(namespaces.findByIdIn(List.of(10L))).thenReturn(List.of(ns));
        when(current.getId()).thenReturn(2L); when(current.getPluginId()).thenReturn(1L);
        when(current.getVersion()).thenReturn("2.0.0"); when(current.getPublishedAt()).thenReturn(Instant.ofEpochSecond(2L));
        when(old.getId()).thenReturn(3L); when(old.getPluginId()).thenReturn(1L);
        when(old.getVersion()).thenReturn("1.0.0"); when(old.getPublishedAt()).thenReturn(Instant.ofEpochSecond(1L));
        when(versions.findPublishedByPluginIdIn(List.of(1L))).thenReturn(List.of(current, old));
        query = new PluginIndexQueryRepository(em, namespaces, versions, mock(PluginLabelRepository.class),
                mock(LabelDefinitionRepository.class), mock(LabelTranslationRepository.class), reports,
                new PluginNamespaceContexts(), mock(PluginOwnerDisplayNames.class));
    }
    private PluginScanReport report(long version, PluginScanVerdict verdict, String fingerprint) {
        PluginScanReport r = mock(PluginScanReport.class); when(r.getPluginVersionId()).thenReturn(version);
        when(r.getVerdict()).thenReturn(verdict); when(r.getFingerprint()).thenReturn(fingerprint);
        return r;
    }
    @Test void latestRedCannotFallBackToHistoricallyClearVersion() {
        var red = report(2L, PluginScanVerdict.RED, "new");
        var oldClear = report(3L, PluginScanVerdict.CLEAR, null);
        when(reports.findLatestSucceededByVersionIdIn(anyList())).thenReturn(List.of(red, oldClear));
        waivers(List.of());
        assertThat(query.loadIndexablePlugins(20).entries()).isEmpty();
        verify(reports).findLatestSucceededByVersionIdIn(List.of(2L,3L));
        verify(reports, never()).findById(anyLong());
    }
    @Test void latestSuccessfulReportSuppliesFingerprintAndMissingHistoryIsOmitted() {
        when(current.getScanReportId()).thenReturn(99L);
        when(current.getScanVerdict()).thenReturn(PluginScanVerdict.RED);
        var latest = report(2L, PluginScanVerdict.REVIEW, null); when(latest.getTarballSha512()).thenReturn("latest-sha");
        when(reports.findLatestSucceededByVersionIdIn(anyList())).thenReturn(List.of(latest));
        var entries = query.loadIndexablePlugins(20).entries();
        assertThat(entries).hasSize(1); assertThat(entries.getFirst().versions()).hasSize(1);
        assertThat(entries.getFirst().versions().getFirst().reportTarballSha512()).isEqualTo("latest-sha");
    }
    @Test void redWaiverMustMatchPackageVersionAndFingerprint() {
        var red = report(2L, PluginScanVerdict.RED, "new");
        when(reports.findLatestSucceededByVersionIdIn(anyList())).thenReturn(List.of(red));
        PluginScanWaiver wrong = new PluginScanWaiver("pkg", "2.0.0", "old", "admin", "reason");
        waivers(List.of(wrong)); assertThat(query.loadIndexablePlugins(20).entries()).isEmpty();
        PluginScanWaiver matching = new PluginScanWaiver("pkg", "2.0.0", "new", "admin", "reason");
        waivers(List.of(matching)); assertThat(query.loadIndexablePlugins(20).entries()).hasSize(1);
    }
    @Test void noReportsFailsClosed() {
        assertThat(query.loadIndexablePlugins(20).entries()).isEmpty();
    }
    @Test void emptyRequestDoesNotLoadReports() {
        assertThat(query.loadIndexablePlugins(0).entries()).isEmpty(); verifyNoInteractions(reports);
    }
    @SuppressWarnings("unchecked") private void waivers(List<PluginScanWaiver> values) {
        TypedQuery<PluginScanWaiver> q = mock(TypedQuery.class);
        when(em.createQuery(anyString(), eq(PluginScanWaiver.class))).thenReturn(q);
        when(q.setParameter(anyString(), any())).thenReturn(q); when(q.getResultList()).thenReturn(values);
    }
}
