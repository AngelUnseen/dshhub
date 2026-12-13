package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.service.AuditRequestContext;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 手动重试构建的三道门：权限、前置状态、结果唯一。
 *
 * <p>最容易写错的是第二道：{@code BUILDING} 必须**静默成功**（双击按钮、前端轮询重复提交都不该报错），
 * 而其余所有非失败状态必须 409——给一个已上架或待审的版本再构建一次，只会重算一份没人用的产物，
 * 还会把版本从已上架拉回在途。
 */
class PluginBuildRetryServiceTest {

    private static final long NAMESPACE_ID = 1L;
    private static final long PLUGIN_ID = 31L;
    private static final long VERSION_ID = 41L;
    private static final String AUTHOR = "author-1";
    private static final String SLUG = "demo";
    private static final String VERSION = "1.2.3";
    private static final AuditRequestContext CONTEXT = new AuditRequestContext("127.0.0.1", "test");

    private NamespaceRepository namespaces;
    private PluginRepository plugins;
    private PluginVersionRepository versions;
    private PluginVersionStateService versionState;
    private PluginBuildRetryService service;

    @BeforeEach
    void setUp() {
        namespaces = mock(NamespaceRepository.class);
        plugins = mock(PluginRepository.class);
        versions = mock(PluginVersionRepository.class);
        versionState = mock(PluginVersionStateService.class);
        service = new PluginBuildRetryService(namespaces, plugins, versions, versionState);

        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespaces.findBySlug("team-a")).thenReturn(Optional.of(namespace));
        when(plugins.findByNamespaceIdAndSlug(NAMESPACE_ID, SLUG)).thenReturn(Optional.of(plugin()));
    }

    @Test
    void theAuthorCanRetryAFailedBuild() {
        givenVersion(PluginVersionStatus.BUILD_FAILED);

        service.retryBuild("team-a", SLUG, VERSION, AUTHOR, Map.of(), Set.of(), CONTEXT);

        verify(versionState).retryBuild(VERSION_ID, AUTHOR, CONTEXT);
    }

    @Test
    void retryingWhileAlreadyBuildingIsSilentSuccess() {
        // 双击「重试构建」、或前端轮询时重复提交：不能报错，也不能把任务行再归零一次。
        givenVersion(PluginVersionStatus.BUILDING);

        service.retryBuild("team-a", SLUG, VERSION, AUTHOR, Map.of(), Set.of(), CONTEXT);

        verify(versionState, never()).retryBuild(anyLong(), anyString(), any());
    }

    @Test
    void aListedOrInReviewVersionCannotBeRebuilt() {
        for (PluginVersionStatus status : new PluginVersionStatus[] {
                PluginVersionStatus.PUBLISHED, PluginVersionStatus.PENDING_REVIEW,
                PluginVersionStatus.SCANNING, PluginVersionStatus.PUBLISHING, PluginVersionStatus.YANKED}) {
            givenVersion(status);

            assertThatThrownBy(() ->
                    service.retryBuild("team-a", SLUG, VERSION, AUTHOR, Map.of(), Set.of(), CONTEXT))
                    .as(status.name())
                    .isInstanceOfSatisfying(DomainConflictException.class,
                            failure -> assertThat(failure.errorCode()).isEqualTo("PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE"));
        }
        verify(versionState, never()).retryBuild(anyLong(), anyString(), any());
    }

    @Test
    void aStrangerWithoutARoleIsForbidden() {
        givenVersion(PluginVersionStatus.BUILD_FAILED);

        assertThatThrownBy(() ->
                service.retryBuild("team-a", SLUG, VERSION, "stranger", Map.of(), Set.of(), CONTEXT))
                .isInstanceOf(DomainForbiddenException.class);
        verify(versionState, never()).retryBuild(anyLong(), anyString(), any());
    }

    @Test
    void aNamespaceAdminMayRetryOnBehalfOfTheAuthor() {
        givenVersion(PluginVersionStatus.BUILD_FAILED);

        service.retryBuild("team-a", SLUG, VERSION, "admin-1",
                Map.of(NAMESPACE_ID, NamespaceRole.ADMIN), Set.of(), CONTEXT);

        verify(versionState).retryBuild(VERSION_ID, "admin-1", CONTEXT);
    }

    @Test
    void aPlatformAdminMayRetryOnBehalfOfTheAuthor() {
        givenVersion(PluginVersionStatus.BUILD_FAILED);

        service.retryBuild("team-a", SLUG, VERSION, "ops-1", Map.of(), Set.of("SKILL_ADMIN"), CONTEXT);

        verify(versionState).retryBuild(VERSION_ID, "ops-1", CONTEXT);
    }

    @Test
    void anUnknownVersionIsNotFoundRatherThanForbidden() {
        givenVersion(PluginVersionStatus.BUILD_FAILED);
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, "9.9.9")).thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                service.retryBuild("team-a", SLUG, "9.9.9", AUTHOR, Map.of(), Set.of(), CONTEXT))
                .isInstanceOf(DomainNotFoundException.class);
    }

    // ---- helpers ----

    private void givenVersion(PluginVersionStatus status) {
        PluginVersion version = PluginVersion.newSubmission(PLUGIN_ID, VERSION, PluginSourceType.NPM,
                PluginSubmitSource.ZIP, AUTHOR);
        setField(version, "id", VERSION_ID);
        version.setStatus(status);
        when(versions.findByPluginIdAndVersion(PLUGIN_ID, VERSION)).thenReturn(Optional.of(version));
    }

    private Plugin plugin() {
        Plugin plugin = new Plugin(NAMESPACE_ID, SLUG, "@scope/demo", AUTHOR, PluginVisibility.PUBLIC);
        setField(plugin, "id", PLUGIN_ID);
        return plugin;
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
