package com.scb.dshhub.domain.plugin.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import java.lang.reflect.Field;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 插件侧生命周期投影的口径保护：与技能侧 {@code SkillLifecycleProjectionService} 同名同义，
 * 包括草稿预览的可见范围（作者本人 + 空间 {@code ADMIN} / {@code OWNER}）。
 */
class PluginLifecycleProjectionServiceTest {

    private static final long PLUGIN_ID = 10L;
    private static final String OWNER = "author-1";

    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginPublicationTaskRepository publicationTasks =
            mock(PluginPublicationTaskRepository.class);
    private final com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository buildTasks =
            mock(com.scb.dshhub.domain.plugin.build.PluginBuildTaskRepository.class);
    private final PluginLifecycleProjectionService service =
            new PluginLifecycleProjectionService(versions, publicationTasks, buildTasks,
                    new com.fasterxml.jackson.databind.ObjectMapper());

    @Test
    @DisplayName("在途版本的代发诊断取自任务行：认领次数与末次错误码，不读版本行")
    void publicationDiagnosticsComeFromTheTaskRow() {
        PluginVersion publishing = new PluginVersion(PLUGIN_ID, "1.2.0", PluginSourceType.NPM,
                PluginSubmitSource.ZIP, OWNER);
        setField(publishing, "id", 40L);
        setField(publishing, "status", PluginVersionStatus.PUBLISH_FAILED);
        setField(publishing, "createdAt", Instant.parse("2026-11-30T08:00:00Z"));
        PluginPublicationTask task = new PluginPublicationTask(40L, Instant.parse("2026-11-30T08:00:00Z"));
        setField(task, "attemptCount", 3);
        setField(task, "lastErrorCode", "PLUGIN_NPM_UNAUTHORIZED");
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID))).thenReturn(List.of());
        when(versions.findByPluginId(PLUGIN_ID)).thenReturn(List.of(publishing));
        when(publicationTasks.findByVersionIdIn(List.of(40L))).thenReturn(List.of(task));

        var projection = service.projectForOwnerSummary(plugin());

        assertThat(projection.ownerPreviewVersion().publishAttempt()).isEqualTo(3);
        assertThat(projection.ownerPreviewVersion().publishError()).isEqualTo("PLUGIN_NPM_UNAUTHORIZED");
    }

    @Test
    @DisplayName("已上架版本取最新：publishTimestamp 大的一版胜出（不是最旧的那一版）")
    void publishedVersionIsTheNewestListedVersion() {
        PluginVersion older = publishedVersion(20L, "1.0.0", 1_700_000_100L);
        PluginVersion newer = publishedVersion(21L, "1.1.0", 1_700_000_200L);
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID))).thenReturn(List.of(older, newer));
        when(versions.findByPluginId(PLUGIN_ID)).thenReturn(List.of(older, newer));

        var projection = service.projectForOwnerSummary(plugin());

        assertThat(projection.publishedVersion().version()).isEqualTo("1.1.0");
        assertThat(projection.headlineVersion()).isEqualTo(projection.publishedVersion());
        assertThat(projection.ownerPreviewVersion()).isNull();
        assertThat(projection.resolutionMode()).isEqualTo(PluginLifecycleProjectionService.ResolutionMode.PUBLISHED);
    }

    @Test
    @DisplayName("作者视角：已上架 + 更新的待审版本 → headline 仍是已上架版本，预览单独给出")
    void ownerSeesThePublishedHeadlinePlusANewerPreview() {
        PluginVersion published = publishedVersion(20L, "1.0.0", 1_700_000_100L);
        PluginVersion pending = pendingVersion(30L, "1.1.0", Instant.parse("2026-11-26T08:00:00Z"));
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID))).thenReturn(List.of(published));
        when(versions.findByPluginId(PLUGIN_ID)).thenReturn(List.of(published, pending));

        var projection = service.projectForViewer(plugin(), OWNER, Map.of());

        assertThat(projection.resolutionMode()).isEqualTo(PluginLifecycleProjectionService.ResolutionMode.PUBLISHED);
        assertThat(projection.headlineVersion().version()).isEqualTo("1.0.0");
        assertThat(projection.ownerPreviewVersion().version()).isEqualTo("1.1.0");
        assertThat(projection.ownerPreviewVersion().status()).isEqualTo(PluginVersionStatus.PENDING_REVIEW.name());
    }

    @Test
    @DisplayName("草稿预览可见范围与技能侧一致：作者 + 空间 ADMIN/OWNER 能看，普通成员/外人/匿名不能")
    void previewIsVisibleToOwnersAndNamespaceAdmins() {
        PluginVersion published = publishedVersion(20L, "1.0.0", 1_700_000_100L);
        PluginVersion pending = pendingVersion(30L, "1.1.0", Instant.parse("2026-11-26T08:00:00Z"));
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID))).thenReturn(List.of(published));
        when(versions.findByPluginId(PLUGIN_ID)).thenReturn(List.of(published, pending));

        record Case(String viewer, Map<Long, NamespaceRole> roles, boolean seesPreview) {}
        List<Case> cases = List.of(
                new Case(OWNER, Map.of(), true),
                new Case(OWNER, Map.of(1L, NamespaceRole.MEMBER), true),
                new Case("ns-admin", Map.of(1L, NamespaceRole.ADMIN), true),
                new Case("ns-owner", Map.of(1L, NamespaceRole.OWNER), true),
                new Case("member", Map.of(1L, NamespaceRole.MEMBER), false),
                new Case("stranger", Map.of(), false),
                new Case("other-ns-admin", Map.of(2L, NamespaceRole.ADMIN), false),
                new Case(null, Map.of(), false));

        for (Case item : cases) {
            var projection = service.projectForViewer(plugin(), item.viewer(), item.roles());
            // headline 始终是已上架版本：在途草稿不会顶替当前展示版本。
            assertThat(projection.headlineVersion().version()).isEqualTo("1.0.0");
            assertThat(projection.resolutionMode())
                    .isEqualTo(PluginLifecycleProjectionService.ResolutionMode.PUBLISHED);
            if (item.seesPreview()) {
                assertThat(projection.ownerPreviewVersion())
                        .as("viewer=%s roles=%s", item.viewer(), item.roles())
                        .isNotNull();
                assertThat(projection.ownerPreviewVersion().version()).isEqualTo("1.1.0");
            } else {
                assertThat(projection.ownerPreviewVersion())
                        .as("viewer=%s roles=%s", item.viewer(), item.roles())
                        .isNull();
            }
        }
    }

    @Test
    @DisplayName("未上架插件：作者拿到 OWNER_PREVIEW，headline 就是这份草稿；普通成员什么都拿不到")
    void unpublishedPluginOnlyResolvesForItsOwner() {
        PluginVersion pending = pendingVersion(30L, "0.1.0", Instant.parse("2026-11-26T08:00:00Z"));
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID))).thenReturn(List.of());
        when(versions.findByPluginId(PLUGIN_ID)).thenReturn(List.of(pending));

        var ownerView = service.projectForViewer(plugin(), OWNER, Map.of());
        assertThat(ownerView.resolutionMode())
                .isEqualTo(PluginLifecycleProjectionService.ResolutionMode.OWNER_PREVIEW);
        assertThat(ownerView.headlineVersion()).isEqualTo(ownerView.ownerPreviewVersion());
        assertThat(ownerView.publishedVersion()).isNull();

        var strangerView = service.projectForViewer(plugin(), "stranger", Map.of());
        assertThat(strangerView.resolutionMode()).isEqualTo(PluginLifecycleProjectionService.ResolutionMode.NONE);
        assertThat(strangerView.headlineVersion()).isNull();
        assertThat(strangerView.publishedVersion()).isNull();
        assertThat(strangerView.ownerPreviewVersion()).isNull();
    }

    @Test
    @DisplayName("已结算的历史不冒泡：早于上架版本的拒绝记录不当成进行中的工作")
    void rejectedHistoryOlderThanThePublishedVersionIsSettled() {
        PluginVersion rejected = pendingVersion(19L, "0.9.0", Instant.parse("2023-01-01T00:00:00Z"));
        setField(rejected, "status", PluginVersionStatus.REJECTED);
        PluginVersion published = publishedVersion(20L, "1.0.0", 1_700_000_100L);
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID))).thenReturn(List.of(published));
        when(versions.findByPluginId(PLUGIN_ID)).thenReturn(List.of(rejected, published));

        var projection = service.projectForViewer(plugin(), OWNER, Map.of());

        assertThat(projection.ownerPreviewVersion()).isNull();
        assertThat(projection.resolutionMode()).isEqualTo(PluginLifecycleProjectionService.ResolutionMode.PUBLISHED);
    }

    @Test
    @DisplayName("版本投影从元数据快照解析展示名与简介，与技能侧同名同义")
    void versionProjectionParsesDisplayNameAndShortDescriptionFromTheSnapshot() {
        PluginVersion published = publishedVersion(20L, "1.0.0", 1_700_000_100L);
        published.setParsedMetadataJson("""
                {"name":"dsh-plugin-hello","description":"一句话简介","version":"1.0.0",
                 "body":null,"frontmatter":{"name":"dsh-plugin-hello"},"displayNameOverride":null,
                 "shortDescriptionOverride":null,"overviewOverride":null,"presentationInheritedFrom":null}
                """);
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID))).thenReturn(List.of(published));
        when(versions.findByPluginId(PLUGIN_ID)).thenReturn(List.of(published));

        var projection = service.projectForViewer(plugin(), null, Map.of());

        assertThat(projection.publishedVersion().id()).isEqualTo(20L);
        assertThat(projection.publishedVersion().status()).isEqualTo(PluginVersionStatus.PUBLISHED.name());
        assertThat(projection.publishedVersion().parsedMetadataJson()).contains("dsh-plugin-hello");
        assertThat(projection.publishedVersion().displayName()).isEqualTo("dsh-plugin-hello");
        assertThat(projection.publishedVersion().summary()).isEqualTo("一句话简介");
    }

    @Test
    @DisplayName("历史快照里没有可解析的键时，版本投影的展示字段为空而不是抛错")
    void legacySnapshotWithoutPresentationKeysProjectsNulls() {
        PluginVersion published = publishedVersion(21L, "1.0.1", 1_700_000_200L);
        published.setParsedMetadataJson("{\"enginesDsh\":\">=1.0.0\",\"submissionSource\":\"npm\"}");
        when(versions.findPublishedByPluginIdIn(List.of(PLUGIN_ID))).thenReturn(List.of(published));
        when(versions.findByPluginId(PLUGIN_ID)).thenReturn(List.of(published));

        var projection = service.projectForViewer(plugin(), null, Map.of());

        assertThat(projection.publishedVersion().displayName()).isNull();
        assertThat(projection.publishedVersion().summary()).isNull();
    }

    // ---------------------------------------------------------------- fixtures

    private static Plugin plugin() {
        Plugin plugin = new Plugin(1L, "hello", "dsh-plugin-hello", OWNER, PluginVisibility.PUBLIC);
        setField(plugin, "id", PLUGIN_ID);
        return plugin;
    }

    private static PluginVersion publishedVersion(Long id, String version, long publishTimestamp) {
        PluginVersion row = new PluginVersion(PLUGIN_ID, version, PluginSourceType.NPM,
                PluginSubmitSource.NPM, OWNER);
        setField(row, "id", id);
        setField(row, "createdAt", Instant.ofEpochSecond(publishTimestamp));
        row.setStatus(PluginVersionStatus.UPLOADED);
        row.markPublished(Instant.ofEpochSecond(publishTimestamp));
        return row;
    }

    private static PluginVersion pendingVersion(Long id, String version, Instant createdAt) {
        PluginVersion row = new PluginVersion(PLUGIN_ID, version, PluginSourceType.NPM,
                PluginSubmitSource.NPM, OWNER);
        setField(row, "id", id);
        setField(row, "status", PluginVersionStatus.PENDING_REVIEW);
        setField(row, "createdAt", createdAt);
        return row;
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot set " + name, e);
        }
    }
}
