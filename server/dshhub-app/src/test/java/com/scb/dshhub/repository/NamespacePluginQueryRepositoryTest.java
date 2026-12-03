package com.scb.dshhub.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.label.LabelDefinition;
import com.scb.dshhub.domain.label.LabelType;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginLabel;
import com.scb.dshhub.domain.plugin.scan.PluginScanReport;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.service.PluginVisibilityActor;
import com.scb.dshhub.domain.plugin.scan.ScanReportStatus;
import com.scb.dshhub.dto.PluginCardResponse;
import com.scb.dshhub.service.plugin.PluginIndexService;
import com.scb.dshhub.service.plugin.PluginNamespaceContexts;
import com.scb.dshhub.service.plugin.PluginQueryService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
            var publicTag = new LabelDefinition("public-tag", LabelType.RECOMMENDED, true, 2, "owner");
            session.persist(publicTag);
            plugin(session, "public", PluginVisibility.PUBLIC, publicTag);
            report(session, drift, 1, PluginScanVerdict.CLEAR, "1");
            report(session, drift, 2, PluginScanVerdict.RED, "2");
            report(session, firstRed, 1, PluginScanVerdict.RED, "2");
            transaction.commit();

            var namespaces = mock(NamespaceRepository.class);
            var namespace = mock(Namespace.class);
            when(namespace.getId()).thenReturn(1L);
            when(namespace.getSlug()).thenReturn("team");
            when(namespace.getStatus()).thenReturn(NamespaceStatus.ACTIVE);
            when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
            when(namespaces.findByIdIn(anyList())).thenReturn(List.of(namespace));
            var index = mock(PluginIndexService.class);
            when(index.state()).thenReturn(new PluginIndexService.IndexStateView(false, 1, Instant.EPOCH, 0));
            var query = new PluginPageQueryRepository(session, namespaces, mock(PluginVersionRepository.class),
                    new PluginNamespaceContexts(), mock(PluginQueryService.class),
                    mock(PluginLabelQueryRepository.class), new NamespacePluginQueryRepository(session, index));

            var member = PluginVisibilityActor.of("member", Set.of(1L), false);
            var sort = PluginPageQueryRepository.MarketSort.NEWEST;
            var rows = query.loadSearchPage(null, "team", List.of("pick"), sort, 0, 20, false, member).items();
            assertThat(rows).extracting(PluginCardResponse::slug)
                    .containsExactlyInAnyOrder("drift", "first-red");
            assertThat(rows).allSatisfy(row -> {
                assertThat(row.statusKey()).isEqualTo("plugin.visibility.status.namespaceOnly");
                assertThat(row.noticeKey()).isEqualTo("plugin.visibility.notice.namespaceOnly");
                assertThat(row.management().indexStatus()).isEqualTo(PluginCardResponse.IndexStatus.notPublic);
                assertThat(row.management().driftHit()).isEqualTo(row.slug().equals("drift"));
                assertThat(row.management().canManageVisibility()).isFalse();
            });
            var filtered = query.loadSearchPage("first", "team", List.of("pick"), sort, 0, 1, false, member);
            assertThat(filtered.total()).isEqualTo(1);
            assertThat(filtered.items()).extracting(PluginCardResponse::slug).containsExactly("first-red");
            assertThat(query.loadSearchPage(null, "team", List.of("missing"), sort, 0, 20, false, member)
                    .items()).isEmpty();
            for (var actor : List.of(PluginVisibilityActor.anonymous(),
                    PluginVisibilityActor.of("outsider", Set.of(2L), false))) {
                var publicRows = query.loadSearchPage(null, "team", null, sort, 0, 20, false, actor).items();
                assertThat(publicRows).extracting(PluginCardResponse::slug).containsExactly("public");
                assertThat(publicRows).allSatisfy(row -> assertThat(row.management()).isNull());
            }
        }
    }

    private static PluginVersion plugin(Session session, String slug, PluginVisibility visibility,
                                        LabelDefinition label) {
        var plugin = new Plugin(1L, slug, "dsh-" + slug, "owner", visibility);
        session.persist(plugin);
        var version = new PluginVersion(plugin.getId(), "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, "owner");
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
