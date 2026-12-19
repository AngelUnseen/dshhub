package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatsRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.PluginVisibilityChecker;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.dto.MessageResponse;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 复制提示词计数的应用编排。
 *
 * <p>四条不变量：只有看得见的插件才计数（匿名只看得见公开且已上架的）、只有存在已上架版本才计数
 * （版本取自已上架指针，不由客户端传）、匿名调用方同样计数（与技能侧下载同口径：计请求次数，
 * 不计人数）、两处计数器同一次调用双写。
 */
class PluginUsageAppServiceTest {

    private static final long NAMESPACE_ID = 4L;
    private static final long PLUGIN_ID = 7L;
    private static final long PUBLISHED_VERSION_ID = 30L;

    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionStatsRepository versionStats = mock(PluginVersionStatsRepository.class);
    private final RbacService rbac = mock(RbacService.class);
    private final PluginUsageAppService service = new PluginUsageAppService(
            namespaces, plugins, versionStats, new PluginVisibilityChecker(), rbac);

    @Test
    void publishedPluginCountsBothTheVersionAndThePluginTotal() {
        givenNamespace();
        givenPlugin(publishedPlugin(PluginVisibility.PUBLIC));

        MessageResponse response = service.recordPromptCopy("team", "hello", "reader", Map.of());

        assertThat(response).isNotNull();
        // 版本取自已上架指针：与页面上那条提示词同一个版本。
        verify(versionStats).incrementPromptCopyCount(PUBLISHED_VERSION_ID, PLUGIN_ID);
        verify(plugins).incrementPromptCopyCount(PLUGIN_ID);
    }

    @Test
    void anonymousCopyOfAPublicPluginIsCounted() {
        // 与技能侧下载同口径：匿名也计数。口径是"请求次数"，所以这里不关心调用方是谁。
        givenNamespace();
        givenPlugin(publishedPlugin(PluginVisibility.PUBLIC));

        MessageResponse response = service.recordPromptCopy("team", "hello", null, Map.of());

        assertThat(response).isNotNull();
        verify(versionStats).incrementPromptCopyCount(PUBLISHED_VERSION_ID, PLUGIN_ID);
        verify(plugins).incrementPromptCopyCount(PLUGIN_ID);
    }

    @Test
    void anonymousCopyOfAPrivatePluginIsRejectedAndCountsNothing() {
        // 匿名不等于"谁都能计数"：私有插件匿名看不见，复制这件事本身不成立。
        givenNamespace();
        givenPlugin(publishedPlugin(PluginVisibility.PRIVATE));

        assertThatThrownBy(() -> service.recordPromptCopy("team", "hello", null, Map.of()))
                .isInstanceOf(DomainForbiddenException.class);

        verifyNoInteractions(versionStats);
        verify(plugins, org.mockito.Mockito.never()).incrementPromptCopyCount(any());
    }

    @Test
    void pluginWithoutPublishedVersionIsRejectedAndCountsNothing() {
        givenNamespace();
        // 作者本人能看见自己的草稿，因此这里轮到"还没有已上架版本"这一条兜住。
        Plugin draft = draftPlugin();
        givenPlugin(draft);

        assertThatThrownBy(() -> service.recordPromptCopy("team", "hello", "author", Map.of()))
                .isInstanceOf(DomainConflictException.class);

        verifyNoInteractions(versionStats);
        verify(plugins, org.mockito.Mockito.never()).incrementPromptCopyCount(any());
    }

    @Test
    void invisiblePluginIsRejectedAndCountsNothing() {
        givenNamespace();
        givenPlugin(publishedPlugin(PluginVisibility.PRIVATE));

        assertThatThrownBy(() -> service.recordPromptCopy("team", "hello", "stranger", Map.of()))
                .isInstanceOf(DomainForbiddenException.class);

        verifyNoInteractions(versionStats);
        verify(plugins, org.mockito.Mockito.never()).incrementPromptCopyCount(any());
    }

    @Test
    void unknownNamespaceAndUnknownPluginAreBadRequests() {
        when(namespaces.findBySlug("missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.recordPromptCopy("missing", "hello", "reader", Map.of()))
                .isInstanceOf(DomainBadRequestException.class);

        givenNamespace();
        when(plugins.findByNamespaceIdAndSlug(NAMESPACE_ID, "ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.recordPromptCopy("team", "ghost", "reader", Map.of()))
                .isInstanceOf(DomainBadRequestException.class);

        verifyNoInteractions(versionStats);
    }

    private void givenNamespace() {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(NAMESPACE_ID);
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes(any())).thenReturn(Set.of());
    }

    private void givenPlugin(Plugin plugin) {
        when(plugins.findByNamespaceIdAndSlug(NAMESPACE_ID, "hello")).thenReturn(Optional.of(plugin));
    }

    private static Plugin publishedPlugin(PluginVisibility visibility) {
        Plugin plugin = new Plugin(NAMESPACE_ID, "hello", "demo-plugin", "author", visibility);
        ReflectionTestUtils.setField(plugin, "id", PLUGIN_ID);
        ReflectionTestUtils.setField(plugin, "latestVersionId", PUBLISHED_VERSION_ID);
        return plugin;
    }

    private static Plugin draftPlugin() {
        Plugin plugin = new Plugin(NAMESPACE_ID, "hello", "demo-plugin", "author", PluginVisibility.PRIVATE);
        ReflectionTestUtils.setField(plugin, "id", PLUGIN_ID);
        return plugin;
    }
}
