package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.service.AuditRequestContext;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 手动重试一次失败的服务端构建。
 *
 * <p>形态照 {@code PluginPublishRetryService}，三条规则同构：
 *
 * <ol>
 *   <li><b>权限双向</b>：作者本人、空间 OWNER/ADMIN、平台管理员（SKILL_ADMIN / SUPER_ADMIN）；
 *       其余 403，且状态与审计都不动；</li>
 *   <li><b>前置只认失败态</b>：{@code BUILD_FAILED} 才能重试；{@code BUILDING} 直接返回 200
 *       （双击与轮询重复提交不该报错），其余状态 409——一个已上架、待审或已推翻的版本
 *       再构建一次没有任何意义，只会重算一份没人用的产物；</li>
 *   <li><b>结果只有一件事</b>：任务行归零、版本回到 {@code BUILDING}，worker 下一轮自然接手。
 *       不重走受理、不重写源码、不动头像与可见范围。</li>
 * </ol>
 *
 * <p>重试计数归零是有意的：作者点重试之前通常刚改完构建脚本（{@code files} 漏了 {@code lib/}、
 * {@code main} 写错），不该被上一轮的次数直接判死。
 */
@Service
public class PluginBuildRetryService {

    private static final Set<String> PLATFORM_ADMIN_ROLES = Set.of("SKILL_ADMIN", "SUPER_ADMIN");

    private static final String NOT_RETRYABLE = "PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE";

    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginVersionStateService versionState;

    public PluginBuildRetryService(NamespaceRepository namespaces,
                                   PluginRepository plugins,
                                   PluginVersionRepository versions,
                                   PluginVersionStateService versionState) {
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.versions = versions;
        this.versionState = versionState;
    }

    /**
     * 发起一次构建重试。
     *
     * @throws com.scb.dshhub.domain.shared.exception.LocalizedDomainException 403（无权限）/ 409（状态不允许）
     * @throws DomainNotFoundException 空间、插件或版本不存在（404）
     */
    @Transactional
    public void retryBuild(String namespaceSlug, String pluginSlug, String version,
                           String actorId, Map<Long, NamespaceRole> roles,
                           Set<String> platformRoles, AuditRequestContext context) {
        Namespace namespace = namespaces.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", namespaceSlug));
        Plugin plugin = plugins.findByNamespaceIdAndSlug(namespace.getId(), pluginSlug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", pluginSlug));
        PluginVersion pluginVersion = versions.findByPluginIdAndVersion(plugin.getId(), version)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", version));

        assertAllowedToRetry(plugin, pluginVersion, actorId, roles, platformRoles);
        if (pluginVersion.getStatus() == PluginVersionStatus.BUILDING) {
            return; // 已经在构建：重复点击与轮询不该报错
        }
        versionState.retryBuild(pluginVersion.getId(), actorId, context);
    }

    private void assertAllowedToRetry(Plugin plugin, PluginVersion version, String actorId,
                                      Map<Long, NamespaceRole> roles, Set<String> platformRoles) {
        boolean author = actorId != null && actorId.equals(version.getCreatedBy());
        NamespaceRole role = roles == null ? null : roles.get(plugin.getNamespaceId());
        boolean namespaceAdmin = role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN;
        boolean platformAdmin = platformRoles != null
                && platformRoles.stream().anyMatch(PLATFORM_ADMIN_ROLES::contains);
        if (!author && !namespaceAdmin && !platformAdmin) {
            throw new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION", Map.of());
        }
        PluginVersionStatus status = version.getStatus();
        if (status != PluginVersionStatus.BUILD_FAILED && status != PluginVersionStatus.BUILDING) {
            throw new DomainConflictException("plugin.error.buildNotRetryable", NOT_RETRYABLE, Map.of());
        }
    }
}
