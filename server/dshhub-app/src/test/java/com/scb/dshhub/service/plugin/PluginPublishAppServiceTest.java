package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.preview.PluginPreview;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewRepository;
import com.scb.dshhub.domain.plugin.preview.PluginPreviewSourceType;
import com.scb.dshhub.domain.plugin.service.PluginGovernanceService;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.repository.PluginVisibilityQueryRepository;
import com.scb.dshhub.storage.ObjectMetadata;
import com.scb.dshhub.storage.ObjectStorageService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * 受理链路的「同坐标」语义（决策：与技能侧 {@code SkillPublishService} 同构）。
 *
 * <p>技能侧对已存在的 {@code name@version} 只有两种结果：已发布过就冲突，从未发布过就
 * <b>替换</b>（{@code deleteReplaceableVersionArtifacts}）。插件侧此前一律返回冲突，
 * 这里钉住改成技能侧语义后的四条判据：
 * <ul>
 *   <li>{@code PUBLISHED} 的坐标永不被顶替；</li>
 *   <li>四个「从未发布」状态可原地复用，删除动作委派给 {@code PluginGovernanceService}；</li>
 *   <li>撤回旧待审<b>先于</b>同坐标判定——否则重传一个正在待审的版本会撞 409；</li>
 *   <li>存在待审的可见范围申请时整条受理被拒（与技能侧同一道闸）。</li>
 * </ul>
 */
class PluginPublishAppServiceTest {

    private static final Long NAMESPACE_ID = 7L;
    private static final Long PLUGIN_ID = 11L;
    private static final String ACTOR = "author";
    private static final Instant NOW = Instant.parse("2026-12-10T08:00:00Z");
    private static final String TARBALL_KEY =
            "plugin/preview/0f8fad5b-d9cb-469f-a165-70867728950e/package.tgz";
    private static final long SIZE = 2048L;

    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginPreviewRepository previews = mock(PluginPreviewRepository.class);
    private final PluginPublishAccessGuard accessGuard = mock(PluginPublishAccessGuard.class);
    private final PluginGovernanceService governance = mock(PluginGovernanceService.class);
    private final PluginVisibilityQueryRepository visibilityRequests = mock(PluginVisibilityQueryRepository.class);
    private final ReviewTaskRepository reviewTasks = mock(ReviewTaskRepository.class);
    private final ObjectStorageService objectStorage = mock(ObjectStorageService.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final RequestIdAccessor requestIdAccessor = mock(RequestIdAccessor.class);

    private final PluginPublishAppService service = new PluginPublishAppService(
            plugins, versions, previews, accessGuard, governance, visibilityRequests, reviewTasks,
            mock(PluginAvatarUploadService.class),
            objectStorage, auditLogService, requestIdAccessor, new ObjectMapper(),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void setUp() {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespace.getSlug()).thenReturn("team");
        when(accessGuard.requireWritableNamespace(eq("team"), eq(ACTOR), any()))
                .thenReturn(namespace);

        PluginPreview preview = PluginPreview.newPreview(ACTOR, PluginPreviewSourceType.ZIP,
                "sha", SIZE, "@team/demo", "1.0.0", TARBALL_KEY, null, null, null,
                NOW, NOW.plusSeconds(3600));
        when(previews.findByTarballKeyForUpdate(TARBALL_KEY)).thenReturn(Optional.of(preview));
        when(objectStorage.exists(TARBALL_KEY)).thenReturn(true);
        when(objectStorage.getMetadata(TARBALL_KEY)).thenReturn(new ObjectMetadata(SIZE, "application/gzip", NOW));

        // createVersion 在 pluginId 非空时仍会自取一次聚合（首建插件走 save 分支）。
        when(plugins.findById(PLUGIN_ID)).thenReturn(Optional.of(mock(Plugin.class)));
        when(versions.save(any(PluginVersion.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(versions.findByPluginIdAndStatus(PLUGIN_ID, PluginVersionStatus.PENDING_REVIEW))
                .thenReturn(List.of());
        when(requestIdAccessor.current()).thenReturn("req-1");
    }

    private PluginPublishCommand command() {
        return PluginPublishCommand.of("team", TARBALL_KEY, "PRIVATE", List.of());
    }

    private void existingVersionWithStatus(PluginVersionStatus status) {
        PluginVersion existing = mock(PluginVersion.class);
        when(existing.getStatus()).thenReturn(status);
        when(existing.getVersion()).thenReturn("1.0.0");
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "1.0.0")).thenReturn(Optional.of(existing));
    }

    private void pluginAlreadyExists() {
        // 包名占用命中 → 走「同坐标」分支；返回 null 表示首次建插件，不受替换逻辑影响。
        Plugin owner = mock(Plugin.class);
        when(owner.getId()).thenReturn(PLUGIN_ID);
        when(owner.getNamespaceId()).thenReturn(NAMESPACE_ID);
        when(owner.getStatus()).thenReturn(PluginStatus.ACTIVE);
        when(plugins.findLockedActiveByPackageName("@team/demo")).thenReturn(Optional.of(owner));
    }

    @Test
    @DisplayName("同坐标已上架：冲突，绝不删除既有版本")
    void publishedCoordinateIsNeverReplaced() {
        pluginAlreadyExists();
        existingVersionWithStatus(PluginVersionStatus.PUBLISHED);

        assertThatThrownBy(() -> service.publish(command(), ACTOR,
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), Set.of(), null))
                .isInstanceOf(DomainConflictException.class);

        verifyNoInteractions(governance);
        verify(versions, never()).save(any(PluginVersion.class));
    }

    @Test
    @DisplayName("同坐标在代发中：冲突（制品已在路上，坐标不可复用）")
    void publishingCoordinateConflicts() {
        pluginAlreadyExists();
        existingVersionWithStatus(PluginVersionStatus.PUBLISHING);

        assertThatThrownBy(() -> service.publish(command(), ACTOR,
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), Set.of(), null))
                .isInstanceOf(DomainConflictException.class);

        verifyNoInteractions(governance);
    }

    @Test
    @DisplayName("同坐标从未发布：删除旧版本后按新提交受理（技能侧替换语义）")
    void unpublishedCoordinateIsReplacedBeforeAccepting() {
        pluginAlreadyExists();
        existingVersionWithStatus(PluginVersionStatus.UPLOADED);

        service.publish(command(), ACTOR, Map.of(NAMESPACE_ID, NamespaceRole.OWNER), Set.of(), null);

        verify(governance).replaceUnpublishedVersion(any(Plugin.class), any(PluginVersion.class),
                eq(ACTOR), eq("req-1"));
        // 替换后仍要建新版本，不是「删掉就算了」。
        verify(versions).save(any(PluginVersion.class));
    }

    @Test
    @DisplayName("撤回旧待审发生在同坐标判定之前（否则重传待审版本会先撞 409）")
    void withdrawHappensBeforeCoordinateCheck() {
        pluginAlreadyExists();
        existingVersionWithStatus(PluginVersionStatus.UPLOADED);

        service.publish(command(), ACTOR, Map.of(NAMESPACE_ID, NamespaceRole.OWNER), Set.of(), null);

        InOrder order = inOrder(versions);
        order.verify(versions).findByPluginIdAndStatus(PLUGIN_ID, PluginVersionStatus.PENDING_REVIEW);
        order.verify(versions).findByPluginIdAndVersion(PLUGIN_ID, "1.0.0");
    }

    @Test
    @DisplayName("存在待审的可见范围申请：整条受理被拒，且不触碰版本表")
    void pendingVisibilityRequestBlocksAcceptance() {
        when(visibilityRequests.pending(PLUGIN_ID)).thenReturn(Optional.of(mock(ReviewTask.class)));
        pluginAlreadyExists();

        assertThatThrownBy(() -> service.publish(command(), ACTOR,
                Map.of(NAMESPACE_ID, NamespaceRole.OWNER), Set.of(), null))
                .isInstanceOf(DomainConflictException.class)
                .hasMessageContaining("plugin.visibility.pending");

        verify(versions, never()).findByPluginIdAndVersion(anyLong(), anyString());
        verifyNoInteractions(governance);
    }
}
