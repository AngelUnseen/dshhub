package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginFileRepository;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.index.PluginIconStorePort;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.review.ReviewKind;
import com.scb.dshhub.domain.review.ReviewPermissionChecker;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewTaskRepository;
import com.scb.dshhub.domain.security.SecurityAuditRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import com.scb.dshhub.storage.ObjectStorageService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 审核文件读取的安全回归：与技能侧共用授权上下文，
 * 文件读取本身委托给 {@link PluginQueryService} 的行 + 对象路径。
 */
class ReviewPluginDetailAppServiceSecurityTest {

    private static final Long VERSION_ID = 12L;
    private static final Long PLUGIN_ID = 14L;
    private static final Long NAMESPACE_ID = 13L;
    private static final Long REVIEW_ID = 91L;
    private static final String PATH = "README.md";
    private static final byte[] TEXT = "review text".getBytes(StandardCharsets.UTF_8);
    private static final String VERSION_KEY = "plugin/staging/12/package.tgz";

    private final ReviewTaskRepository reviewTasks = mock(ReviewTaskRepository.class);
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final ReviewPermissionChecker reviewPermissions = mock(ReviewPermissionChecker.class);
    private final RbacService rbac = mock(RbacService.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginVersion version = mock(PluginVersion.class);
    private final ObjectStorageService storage = mock(ObjectStorageService.class);
    private final PluginQueryService pluginQueryService = mock(PluginQueryService.class);
    private ReviewPluginDetailAppService service;

    @BeforeEach
    void setUp() {
        PluginRepository plugins = mock(PluginRepository.class);
        var plugin = mock(Plugin.class);
        when(plugins.findById(PLUGIN_ID)).thenReturn(Optional.of(plugin));
        when(plugin.getNamespaceId()).thenReturn(NAMESPACE_ID);
        service = new ReviewPluginDetailAppService(versions, mock(PluginFileRepository.class),
                reviewTasks, plugins, namespaces, reviewPermissions, rbac, storage, pluginQueryService,
                new ObjectMapper(), mock(SecurityAuditRepository.class), mock(PluginIconStorePort.class),
                new PluginPublicUrlBuilder("https://hub.example", "/"));
        when(versions.findById(VERSION_ID)).thenReturn(Optional.of(version));
        when(version.getId()).thenReturn(VERSION_ID);
        when(version.getTarballKey()).thenReturn(VERSION_KEY);
    }

    @Test
    @DisplayName("无查看权限时在读文件前拒绝")
    void reviewFileContentRequiresViewAccessBeforeReadingFiles() {
        var task = ReviewTask.forPluginVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author",
                ReviewKind.FIRST_PUBLISH);
        var namespace = new Namespace("team", "Team", "owner");
        when(reviewTasks.findById(REVIEW_ID)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes("outsider")).thenReturn(Set.of());

        assertThatThrownBy(() -> service.getReviewFileContent(REVIEW_ID, PATH, "outsider", Map.of(), false))
                .isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(pluginQueryService);
    }

    @Test
    @DisplayName("preview 走预览读取、缺省走完整读取（与技能侧同名同义）")
    void reviewFileContentDelegatesPreviewOrFullRead() {
        givenReviewerCanView();
        byte[] preview = "preview text".getBytes(StandardCharsets.UTF_8);
        byte[] full = TEXT;
        when(pluginQueryService.getFilePreviewContentByVersionId(VERSION_ID, PATH)).thenReturn(preview);
        when(pluginQueryService.getFileContentByVersionId(VERSION_ID, PATH)).thenReturn(full);

        assertThat(service.getReviewFileContent(REVIEW_ID, PATH, "reviewer", Map.of(), true)).isEqualTo(preview);
        verify(pluginQueryService).getFilePreviewContentByVersionId(VERSION_ID, PATH);

        assertThat(service.getReviewFileContent(REVIEW_ID, PATH, "reviewer", Map.of(), false)).isEqualTo(full);
        verify(pluginQueryService).getFileContentByVersionId(VERSION_ID, PATH);
    }

    @Test
    @DisplayName("非插件审核主体：400，不读文件")
    void reviewFileContentRejectsOtherReviewSubjects() {
        var task = ReviewTask.forSuiteVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author");
        var namespace = new Namespace("team", "Team", "owner");
        when(reviewTasks.findById(REVIEW_ID)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes("reviewer")).thenReturn(Set.of());
        when(reviewPermissions.canViewReview(eq(task), eq("reviewer"), eq(namespace.getType()), any(), any()))
                .thenReturn(true);

        assertThatThrownBy(() -> service.getReviewFileContent(REVIEW_ID, PATH, "reviewer", Map.of(), true))
                .isInstanceOfSatisfying(DomainBadRequestException.class, failure ->
                        assertThat(failure.messageCode()).isEqualTo("review.metadata.no_package"));
        verifyNoInteractions(pluginQueryService);
    }

    @Test
    @DisplayName("文件读取不经插件市场分发源（无 NpmRegistryHttpClient 依赖）")
    void serviceHoldsNoRegistryDependency() {
        assertThat(fieldsAssignableTo(com.scb.dshhub.infra.plugin.npm.NpmRegistryHttpClient.class,
                ReviewPluginDetailAppService.class)).isEmpty();
    }

    private void givenReviewerCanView() {
        var task = ReviewTask.forPluginVersion(VERSION_ID, PLUGIN_ID, NAMESPACE_ID, "1.0.0", "author",
                ReviewKind.FIRST_PUBLISH);
        var namespace = new Namespace("team", "Team", "owner");
        when(reviewTasks.findById(REVIEW_ID)).thenReturn(Optional.of(task));
        when(namespaces.findById(NAMESPACE_ID)).thenReturn(Optional.of(namespace));
        when(rbac.getUserRoleCodes("reviewer")).thenReturn(Set.of());
        when(reviewPermissions.canViewReview(eq(task), eq("reviewer"), eq(namespace.getType()), any(), any()))
                .thenReturn(true);
    }

    private static List<String> fieldsAssignableTo(Class<?> type, Class<?>... holders) {
        var names = new java.util.ArrayList<String>();
        for (Class<?> holder : holders) {
            for (Class<?> current = holder; current != null; current = current.getSuperclass()) {
                for (java.lang.reflect.Field field : current.getDeclaredFields()) {
                    if (type.isAssignableFrom(field.getType())) {
                        names.add(holder.getSimpleName() + "." + field.getName());
                    }
                }
            }
        }
        return names;
    }
}
