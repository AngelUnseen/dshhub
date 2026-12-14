package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.validation.PluginBuildArtifactRule;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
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
    private final PluginPackageValidator validator;
    private final PluginVersionAcceptService acceptService;

    public PluginPublishAppService(PluginPublishAccessGuard accessGuard,
                                   PluginPackageIntakeService intake,
                                   PluginPackageValidator validator,
                                   PluginVersionAcceptService acceptService) {
        this.accessGuard = Objects.requireNonNull(accessGuard);
        this.intake = Objects.requireNonNull(intake);
        this.validator = Objects.requireNonNull(validator);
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
        // 平台只收构建产物：上传的字节必须已经构建好，源码树当场拒绝。
        // 这条闸门先于内容校验——源码包同时会撞上「入口缺失」，而那句话指向「包被改坏了」，
        // 真正可执行的下一步却是「先在本地构建」。判据只有一份，见 PluginBuildArtifactRule。
        PluginBuildArtifactRule.requireBuiltArtifact(pkg.entries(), pkg.metadata(), validator);
        // 与预览同一条校验：包内容规则只存在一份，预览通过后不会再因为包内容被拒。
        validator.requireValid(pkg.entries(), pkg.metadata(), true);
        if ((command.expectedSlug() != null && !command.expectedSlug().equals(com.scb.dshhub.domain.plugin.validation.PluginSlugRules.fromPackageName(pkg.packageName())))
                || (command.expectedPackageName() != null && !command.expectedPackageName().equals(pkg.packageName()))) {
            throw new DomainBadRequestException("error.badRequest");
        }
        assertWarningsConfirmed(pkg.warnings(), command.confirmedWarnings());
        // 与技能侧同口径：只有会话中的 SUPER_ADMIN 直发，API token 提交仍走普通流程。
        boolean autoPublish = tokenCapabilities == null
                && platformRoles != null && platformRoles.contains("SUPER_ADMIN");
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
     * 确认项必须覆盖解析产生的全部提示（与技能侧 {@code SkillPublishController} 同一条闸门）。
     *
     * <p>只校验「有没有漏」，不校验「有没有多」：前端可能因为版本回退多带一个旧的提示码，
     * 那不是风险，拒绝它只会制造无意义的失败。
     *
     * <p>一次报全部漏确认项而不是第一条：用户要勾的是一张清单，分多次拒会让人反复试。
     */
    private void assertWarningsConfirmed(List<String> warnings, List<String> confirmed) {
        List<String> unconfirmed = warnings.stream().filter(warning -> !confirmed.contains(warning)).toList();
        if (unconfirmed.isEmpty()) {
            return;
        }
        throw new DomainBadRequestException("error.plugin.publish.precheck.confirmRequired",
                "PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED",
                Map.of("unconfirmed", unconfirmed));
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
