package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;

import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;


import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginPublicationTask;
import com.scb.dshhub.domain.plugin.PluginPublicationTaskRepository;
import com.scb.dshhub.domain.plugin.PluginStatus;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.AuditRequestContext;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 手动重试发布（design §5.2 手动重试行 / §7.2，端点
 * {@code POST /api/v1/plugins/{ns}/{slug}/versions/{version}/retry}，不带请求体）。
 *
 * <p>三条硬规则：
 * <ol>
 *   <li><b>权限双向</b>：作者本人、空间 OWNER/ADMIN、平台管理员（SKILL_ADMIN / SUPER_ADMIN）
 *       都可发起；其余一律 403，且拒绝时状态与审计都不动；</li>
 *   <li><b>前置只认代发态</b>：版本处于 {@code PUBLISH_FAILED}，或已耗尽重试的 {@code PUBLISHING}；
 *       {@code npm/git} 来源恒不可重试（固定文案业务错误）——它们的制品本就在源上，
 *       审核通过即上架，没有"待发布"这一步；</li>
 *   <li><b>幂等</b>：已在队列中等候（计数为零、无停机原因、退避时间已到）时重复调用
 *       直接返回 200，不改首次审计、不重复入队。</li>
 * </ol>
 *
 * <p>效果只有一件事：重试计数清零、清掉停机原因、{@code next_attempt_at = now} 回到代发队列；
 * 不重走扫描与审核。审核结论在任何路径都不回滚。
 */
@Service
public class PluginPublishRetryService {

    /** 平台治理身份（design §9 权限矩阵）；SKILL_ADMIN 与 SUPER_ADMIN 同权。 */
    private static final Set<String> PLATFORM_ADMIN_ROLES = Set.of("SKILL_ADMIN", "SUPER_ADMIN");

    private static final String NOT_RETRYABLE = "PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE";

    private final NamespaceRepository namespaces;
    private final PluginRepository plugins;
    private final PluginVersionRepository versions;
    private final PluginPublicationTaskRepository publicationTasks;
    private final AuditLogService audit;
    private final RequestIdAccessor requestIds;
    private final Clock clock;
    private final ObjectMapper mapper;

    public PluginPublishRetryService(NamespaceRepository namespaces,
                                     PluginRepository plugins,
                                     PluginVersionRepository versions,
                                     PluginPublicationTaskRepository publicationTasks,
                                     AuditLogService audit,
                                     RequestIdAccessor requestIds,
                                     Clock clock,
                                     ObjectMapper mapper) {
        this.namespaces = namespaces;
        this.plugins = plugins;
        this.versions = versions;
        this.publicationTasks = publicationTasks;
        this.audit = audit;
        this.requestIds = requestIds;
        this.clock = clock;
        this.mapper = mapper;
    }

    /**
     * 发起一次手动重试。
     *
     * @throws LocalizedDomainException 403（无权限）或 409（npm/git / 状态或父插件前置不满足，固定文案）
     * @throws DomainNotFoundException 空间、插件或版本不存在（404）
     */
    @Transactional
    public void retryPublish(String namespaceSlug, String pluginSlug, String version,
                             String actorId, Map<Long, NamespaceRole> roles,
                             Set<String> platformRoles, AuditRequestContext context) {
        Namespace namespace = namespaces.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", namespaceSlug));
        Plugin plugin = plugins.findByNamespaceIdAndSlug(namespace.getId(), pluginSlug)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", pluginSlug));
        PluginVersion pluginVersion = versions.findByPluginIdAndVersion(plugin.getId(), version)
                .orElseThrow(() -> new DomainNotFoundException("error.notFound", version));

        // 先判「这个版本是否处在可重试的族」，再取任务行：没有任何代发任务的版本（比如刚上传、
        // 还在扫描的私有版本）本来就不可重试，若先取任务行，这里会以一个 500 暴露给调用方。
        assertAllowedToRetry(plugin, pluginVersion, actorId, roles, platformRoles);

        Instant now = Instant.now(clock);
        PluginPublicationTask task = publicationTasks.findByVersionId(pluginVersion.getId())
                .orElseThrow(() -> notRetryable());
        if (pluginVersion.getStatus() == PluginVersionStatus.PUBLISHING && !isAlreadyQueued(task, now)) {
            // PUBLISHING 只有「已在队列里等着」才算可重试；正在尝试中的那一次不重排。
            throw notRetryable();
        }
        if (isAlreadyQueued(task, now)) {
            // 幂等：重复调用不改首次审计（design §5.2 手动重试行）。
            return;
        }
        pluginVersion.queuePublishRetry(actorId);
        task.restart(now);
        publicationTasks.save(task);
        versions.save(pluginVersion);
        record(actorId, plugin, pluginVersion, context);
    }

    private static DomainConflictException notRetryable() {
        // 固定文案、不解释来源差异（npm/git 与状态不满足同一句话）。
        return new DomainConflictException("plugin.error.publishNotRetryable", NOT_RETRYABLE, Map.of());
    }

    private void assertAllowedToRetry(Plugin plugin, PluginVersion version,
                                      String actorId, Map<Long, NamespaceRole> roles,
                                      Set<String> platformRoles) {
        boolean author = actorId != null && actorId.equals(version.getCreatedBy());
        NamespaceRole role = roles == null ? null : roles.get(plugin.getNamespaceId());
        boolean namespaceAdmin = role == NamespaceRole.OWNER || role == NamespaceRole.ADMIN;
        boolean platformAdmin = platformRoles != null
                && platformRoles.stream().anyMatch(PLATFORM_ADMIN_ROLES::contains);
        if (!author && !namespaceAdmin && !platformAdmin) {
            throw new DomainForbiddenException("plugin.error.noPermission", "PLUGIN_AUTH_NO_PERMISSION", Map.of());
        }
        if (!version.getSubmissionSource().requiresPublication()) {
            // npm 来源本来就在源上，没有可重试的发布步骤；固定文案，不解释来源差异。
            throw notRetryable();
        }
        PluginVersionStatus status = version.getStatus();
        if (status != PluginVersionStatus.PUBLISH_FAILED && status != PluginVersionStatus.PUBLISHING) {
            // 只有「代发失败」与「已入队但还没跑到」两族可重试；PUBLISHING 那族还要任务行确认
            // 它是在排队而不是正在尝试，那一层判定在取到任务行之后做。
            throw notRetryable();
        }
        if (plugin.isPublished() || plugin.getStatus() == PluginStatus.ARCHIVED) {
            // 父插件已上架说明已有可安装版本，这个版本的重试入口没有意义；归档后不允许再往市场推。
            throw notRetryable();
        }
    }

    /**
     * 已在队列中等候的判定：任务处于 {@code READY}、计数为零、没有末次错误、退避时间已到——
     * 手动重试会把任务重置成这一形态，因此满足这四条的版本必然已由上一次调用（或审核通过）入队。
     */
    private static boolean isAlreadyQueued(PluginPublicationTask task, Instant now) {
        return "READY".equals(task.getStatus())
                && task.getLastErrorCode() == null
                && task.getAttemptCount() == 0
                && !task.getNextAttemptAt().isAfter(now);
    }

    private void record(String actorId, Plugin plugin, PluginVersion version,
                        AuditRequestContext context) {
        try {
            String detail = mapper.writeValueAsString(Map.of(
                    "version", version.getVersion(),
                    "packageName", plugin.getPackageName(),
                    "action", "RETRY"));
            audit.record(actorId, AuditAction.PLUGIN_VERSION_PUBLISH_RETRIED, "PLUGIN_VERSION", version.getId(),
                    requestIds.current(),
                    context == null ? null : context.clientIp(),
                    context == null ? null : context.userAgent(),
                    detail);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Cannot serialize the publish retry audit", exception);
        }
    }
}
