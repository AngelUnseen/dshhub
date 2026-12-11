package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.service.AuditRequestContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * 发布入口：校验身份与空间权限 → 解析包 → 委派受理。
 *
 * <p>与技能侧 {@code SkillPublishAppService} 同职责分层：这一层只做「能不能发」与
 * 「包长什么样」，落库、写对象、写审计全部在 {@link PluginVersionAcceptService} 的事务里。
 * 解析放在事务外，是因为 git 来源要跑一次浅克隆（预算 60s），不能占着数据库连接等网络。
 *
 * <p>不保存任何中间物：解析结果只存在于本次请求的堆内存里，请求结束即消失。
 * 因此不存在「预检遗留的包」需要回收，也不存在「预检与发布不是同一份字节」的漂移——
 * 发布写出的字节就是本次解析出的字节，sha512 也从同一份字节算出。
 */
@Service
public class PluginPublishAppService {

    public static final String AUDIT_ACTION_ACCEPTED = "PLUGIN_VERSION_ACCEPTED";

    private final PluginPublishAccessGuard accessGuard;
    private final PluginPackageIntakeService intake;
    private final PluginVersionAcceptService acceptService;

    public PluginPublishAppService(PluginPublishAccessGuard accessGuard,
                                   PluginPackageIntakeService intake,
                                   PluginVersionAcceptService acceptService) {
        this.accessGuard = Objects.requireNonNull(accessGuard);
        this.intake = Objects.requireNonNull(intake);
        this.acceptService = Objects.requireNonNull(acceptService);
    }

    /**
     * 受理一次发布。
     *
     * <p>顺序：空间写权限 → 可见范围 → 头像入参 → 解析包 → 确认项 → 事务内受理。
     * 解析放在确认项之前，是因为提示码由解析结果产生；放在事务外，是因为它有 I/O 预算。
     */
    public PluginSubmitAccepted publish(PluginPublishCommand command, String actorId,
                                        Map<Long, NamespaceRole> namespaceRoles,
                                        Set<String> platformRoles,
                                        Set<String> tokenCapabilities,
                                        AuditRequestContext auditContext) {
        Namespace namespace = accessGuard.requireWritableNamespace(command.namespaceSlug(), actorId,
                namespaceRoles);
        PluginVisibility visibility = requireVisibility(command.visibility());
        assertAvatarCommand(command);
        PluginPackageIntakeService.Prepared pkg = intake.prepare(command.packageCommand());
        if ((command.expectedSlug() != null && !command.expectedSlug().equals(com.scb.dshhub.domain.plugin.validation.PluginSlugRules.fromPackageName(pkg.packageName())))
                || (command.expectedPackageName() != null && !command.expectedPackageName().equals(pkg.packageName()))) {
            throw new DomainBadRequestException("error.badRequest");
        }
        assertWarningsConfirmed(pkg.warnings(), command.confirmedWarnings());
        // 与技能侧 SkillPublishService 的 isSuperAdmin 同义：直发是提交时身份，落成版本上的标记。
        boolean autoPublish = platformRoles != null && platformRoles.contains("SUPER_ADMIN");
        return acceptService.accept(pkg, command, namespace, visibility, actorId, autoPublish,
                tokenCapabilities, auditContext);
    }

    /**
     * 头像动作与 uploadId 必须同进同退：{@code REPLACE} 必须带一个暂存 id，
     * {@code KEEP} 不允许夹带——与技能侧 {@code SkillPublishAppService} 的判据同形。
     */
    private void assertAvatarCommand(PluginPublishCommand command) {
        boolean replace = command.avatarAction() == PluginPublishCommand.AvatarAction.REPLACE;
        boolean hasUpload = command.avatarUploadId() != null
                && !command.avatarUploadId().isBlank();
        if (replace != hasUpload) {
            throw new DomainBadRequestException("error.badRequest");
        }
    }

    /**
     * 确认项必须覆盖解析产生的全部提示。
     *
     * <p>只校验「有没有漏」，不校验「有没有多」：前端可能因为版本回退多带一个旧的提示码，
     * 那不是风险，拒绝它只会制造无意义的失败。
     */
    private void assertWarningsConfirmed(List<String> warnings, List<String> confirmed) {
        for (String warning : warnings) {
            if (!confirmed.contains(warning)) {
                throw new DomainBadRequestException("plugin.error.warningsUnconfirmed",
                        "PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED",
                        Map.of("unconfirmed", List.of(warning)));
            }
        }
    }

    private PluginVisibility requireVisibility(String raw) {
        if (raw == null || raw.isBlank()) {
            throw visibilityInvalid();
        }
        for (PluginVisibility candidate : PluginVisibility.values()) {
            if (candidate.name().equalsIgnoreCase(raw.trim())) {
                return candidate;
            }
        }
        throw visibilityInvalid();
    }

    private LocalizedDomainException visibilityInvalid() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("field", "visibility");
        details.put("allowedValues", List.of(PluginVisibility.PUBLIC.name(),
                PluginVisibility.NAMESPACE_ONLY.name(), PluginVisibility.PRIVATE.name()));
        return new DomainBadRequestException("plugin.error.visibilityInvalid",
                "PLUGIN_VALIDATION_VISIBILITY_INVALID", details);
    }
}
