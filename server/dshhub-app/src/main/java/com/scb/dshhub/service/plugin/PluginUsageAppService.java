package com.scb.dshhub.service.plugin;

import com.scb.dshhub.auth.rbac.RbacService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatsRepository;
import com.scb.dshhub.domain.plugin.PluginVisibilityChecker;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.dto.MessageResponse;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 插件使用计数的应用编排。
 *
 * <p>只承载一个用例：记录一次「复制安装提示词」。计数口径与技能侧下载计数一致——
 * <b>发生即 +1，不去重、不记日期</b>；写两处，同一事务：
 * <ul>
 *   <li>{@code plugin.prompt_copy_count}：跨版本合计，详情页 / 市场卡片 / 「我的插件」三处的唯一对外值；</li>
 *   <li>{@code plugin_version_stats.prompt_copy_count}：版本明细，与 {@code skill_version_stats} 同形。</li>
 * </ul>
 *
 * <p><b>刻意不做</b>：不写业务审计。复制提示词是高频只读动作，逐次落 {@code audit_log}
 * 只会淹没真正的发布 / 删除 / 授权记录；技能侧下载同样只发业务事件、不写审计。
 *
 * <p>授权沿用读取口径（{@link PluginVisibilityChecker}）：看不见这个插件的人，
 * 复制提示词这件事本身就不成立，计数也不该发生。匿名调用方（{@code userId == null}）
 * 与匿名读同一条规则——公开且已上架的插件可计数，其判定由 checker 负责，这里不做登录墙。
 */
@Service
public class PluginUsageAppService {

    private final NamespaceRepository namespaceRepository;
    private final PluginRepository pluginRepository;
    private final PluginVersionStatsRepository pluginVersionStatsRepository;
    private final PluginVisibilityChecker pluginVisibilityChecker;
    private final RbacService rbacService;

    public PluginUsageAppService(NamespaceRepository namespaceRepository,
                                 PluginRepository pluginRepository,
                                 PluginVersionStatsRepository pluginVersionStatsRepository,
                                 PluginVisibilityChecker pluginVisibilityChecker,
                                 RbacService rbacService) {
        this.namespaceRepository = namespaceRepository;
        this.pluginRepository = pluginRepository;
        this.pluginVersionStatsRepository = pluginVersionStatsRepository;
        this.pluginVisibilityChecker = pluginVisibilityChecker;
        this.rbacService = rbacService;
    }

    /**
     * 记录一次复制安装提示词。
     *
     * <p>版本取自 {@code plugin.latest_version_id}（最新已上架版本），不由客户端传入：
     * 页面上那条提示词就是按这个版本拼出来的，客户端传版本号只会多一个可被篡改的入参。
     *
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param userId 调用方 id；匿名调用时为 {@code null}，计数照常发生（与技能下载同口径）
     * @param userNsRoles 调用方的命名空间角色
     * @return 固定成功消息
     * @throws DomainForbiddenException 调用方看不见该插件（匿名只看得见公开且已上架的）
     * @throws DomainConflictException 该插件还没有任何已上架版本（没有可复制的提示词）
     */
    @Transactional
    public MessageResponse recordPromptCopy(String namespaceSlug,
                                            String pluginSlug,
                                            String userId,
                                            Map<Long, NamespaceRole> userNsRoles) {
        Plugin plugin = resolvePlugin(namespaceSlug, pluginSlug);
        if (!pluginVisibilityChecker.canAccess(plugin, userId, normalizeRoles(userNsRoles), platformRoles(userId))) {
            throw new DomainForbiddenException("error.plugin.access.denied", pluginSlug);
        }

        Long publishedVersionId = plugin.getLatestVersionId();
        if (publishedVersionId == null) {
            throw new DomainConflictException("error.plugin.notPublished", pluginSlug);
        }

        pluginVersionStatsRepository.incrementPromptCopyCount(publishedVersionId, plugin.getId());
        pluginRepository.incrementPromptCopyCount(plugin.getId());
        return new MessageResponse("Prompt copy recorded");
    }

    private Plugin resolvePlugin(String namespaceSlug, String pluginSlug) {
        Namespace namespace = namespaceRepository.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainBadRequestException("error.namespace.slug.notFound", namespaceSlug));
        return pluginRepository.findByNamespaceIdAndSlug(namespace.getId(), pluginSlug)
                .orElseThrow(() -> new DomainBadRequestException("error.plugin.notFound", pluginSlug));
    }

    private Map<Long, NamespaceRole> normalizeRoles(Map<Long, NamespaceRole> userNsRoles) {
        return userNsRoles != null ? userNsRoles : Map.of();
    }

    private Set<String> platformRoles(String userId) {
        return userId == null ? Set.of() : rbacService.getUserRoleCodes(userId);
    }
}
