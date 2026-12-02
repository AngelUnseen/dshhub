package com.iflytek.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iflytek.dshhub.domain.label.LabelDefinition;
import com.iflytek.dshhub.domain.label.LabelType;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.namespace.NamespaceStatus;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginLabel;
import com.iflytek.dshhub.domain.plugin.PluginScanReport;
import com.iflytek.dshhub.domain.plugin.PluginScanVerdict;
import com.iflytek.dshhub.domain.plugin.PluginSourceType;
import com.iflytek.dshhub.domain.plugin.PluginSubmissionSource;
import com.iflytek.dshhub.domain.plugin.PluginVersion;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.domain.plugin.ScanReportStatus;
import com.iflytek.dshhub.service.plugin.PluginIndexService;
import com.iflytek.dshhub.service.plugin.PluginNamespaceContexts;
import java.time.Instant;
import java.util.Optional;
import java.util.List;
import java.util.Set;
import org.hibernate.Session;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;

class NamespacePluginQueryRepositoryTest {
    @Test
    void privateRowsAndFirstRedScansDoNotBecomeVisibleDriftHits() {
        var hibernate = new Configuration()
                .addAnnotatedClass(Plugin.class)
                .addAnnotatedClass(PluginVersion.class)
                .addAnnotatedClass(PluginScanReport.class)
                .addAnnotatedClass(PluginLabel.class)
                .addAnnotatedClass(LabelDefinition.class)
                .setProperty("hibernate.connection.driver_class", "org.h2.Driver")
                .setProperty("hibernate.connection.url",
                        "jdbc:h2:mem:namespace-plugin;MODE=PostgreSQL;INIT=CREATE DOMAIN IF NOT EXISTS JSONB AS JSON")
                .setProperty("hibernate.hbm2ddl.auto", "create-drop");
        try (var factory = hibernate.buildSessionFactory(); var session = factory.openSession()) {
            var transaction = session.beginTransaction();
            var tagged = new LabelDefinition("pick", LabelType.RECOMMENDED, true, 1, "owner");
            session.persist(tagged);
            var drift = plugin(session, "drift", PluginVisibility.NAMESPACE_ONLY, tagged);
            var firstRed = plugin(session, "first-red", PluginVisibility.NAMESPACE_ONLY, tagged);
            plugin(session, "private", PluginVisibility.PRIVATE, tagged);
            report(session, drift, 1, PluginScanVerdict.CLEAR, "1");
            report(session, drift, 2, PluginScanVerdict.RED, "2");
            report(session, firstRed, 1, PluginScanVerdict.RED, "2");
            var indexTag = new LabelDefinition("index", LabelType.RECOMMENDED, true, 2, "owner");
            session.persist(indexTag);
            var waived = plugin(session, "waived", PluginVisibility.PUBLIC, indexTag);
            var unwaived = plugin(session, "unwaived", PluginVisibility.PUBLIC, indexTag);
            for (var version : List.of(waived, unwaived)) {
                version.markListed(1000);
                var red = new PluginScanReport(version.getId(), 1, ScanReportStatus.SUCCESS, PluginScanVerdict.RED, "2", 1);
                red.setPluginVersionId(version.getId());
                session.persist(red);
                version.attachScanReport(red.getId(), PluginScanVerdict.RED);
                session.get(Plugin.class, version.getPluginId()).pointToLatestVersion(version.getId(), PluginScanVerdict.RED);
            }
            waived.markWaivedRed();
            transaction.commit();

            var namespaces = mock(NamespaceRepository.class);
            var namespace = mock(Namespace.class);
            when(namespace.getId()).thenReturn(1L);
            when(namespace.getSlug()).thenReturn("team");
            when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
            when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
            var index = mock(PluginIndexService.class);
            when(index.state()).thenReturn(new PluginIndexService.IndexStateView(false, 1, Instant.EPOCH, 0));
            var versions = mock(PluginVersionRepository.class);
            when(versions.findListedByPluginIdIn(org.mockito.ArgumentMatchers.anyList()))
                    .thenReturn(List.of(waived, unwaived));
            var query = new NamespacePluginQueryRepository(session, namespaces, new PluginNamespaceContexts(),
                    versions, index);

            var member = PluginVisibilityActor.of("member", Set.of(1L), false);
            var rows = query.load("team", "pick", member);
            assertThat(rows).extracting(NamespacePluginQueryRepository.NamespacePluginRow::slug)
                    .containsExactlyInAnyOrder("drift", "first-red");
            assertThat(rows).allSatisfy(row -> {
                assertThat(row.statusKey()).isEqualTo("plugin.visibility.status.namespaceOnly");
                assertThat(row.noticeKey()).isEqualTo("plugin.visibility.notice.namespaceOnly");
                assertThat(row.indexStatus()).isEqualTo(NamespacePluginQueryRepository.IndexStatus.notPublic);
                assertThat(row.driftHit()).isEqualTo(row.slug().equals("drift"));
                assertThat(row.canManageVisibility()).isFalse();
            });
            assertThat(query.load("team", "index", member))
                    .extracting(NamespacePluginQueryRepository.NamespacePluginRow::slug,
                            NamespacePluginQueryRepository.NamespacePluginRow::indexStatus)
                    .containsExactlyInAnyOrder(
                            org.assertj.core.groups.Tuple.tuple("waived", NamespacePluginQueryRepository.IndexStatus.listed),
                            org.assertj.core.groups.Tuple.tuple("unwaived", NamespacePluginQueryRepository.IndexStatus.redLine));
            assertThat(query.load("team", "missing", member)).isEmpty();
            assertThatThrownBy(() -> query.load("team", null, PluginVisibilityActor.of("outsider", Set.of(), false)))
                    .isInstanceOfSatisfying(PluginApiException.class, error -> assertThat(error.statusCode()).isEqualTo(403));
        }
    }

    private static PluginVersion plugin(Session session, String slug, PluginVisibility visibility,
                                        LabelDefinition label) {
        var plugin = new Plugin(1L, slug, "dsh-" + slug, "owner", visibility);
        session.persist(plugin);
        var version = new PluginVersion(plugin.getId(), "1.0.0", PluginSourceType.NPM,
                PluginSubmissionSource.NPM, "owner");
        session.persist(version);
        plugin.markListed(version.getId());
        session.persist(new PluginLabel(plugin.getId(), label.getId(), "owner"));
        return version;
    }

    private static void report(Session session, PluginVersion version, int attempt, PluginScanVerdict verdict,
                               String toolVersion) {
        var report = new PluginScanReport(version.getId(), attempt, ScanReportStatus.SUCCESS, verdict, toolVersion, 1);
        report.setPluginVersionId(version.getId());
        session.persist(report);
    }
}
