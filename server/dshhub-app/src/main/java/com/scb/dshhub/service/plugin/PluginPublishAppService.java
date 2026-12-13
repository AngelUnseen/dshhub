package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.PluginVisibility;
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
    private final com.scb.dshhub.config.PluginBuildProperties buildProperties;
    private final com.scb.dshhub.domain.plugin.validation.ArchiveLimits archiveLimits;

    public PluginPublishAppService(PluginPublishAccessGuard accessGuard,
                                   PluginPackageIntakeService intake,
                                   PluginPackageValidator validator,
                                   PluginVersionAcceptService acceptService,
                                   com.scb.dshhub.config.PluginBuildProperties buildProperties,
                                   com.scb.dshhub.domain.plugin.validation.ArchiveLimits archiveLimits) {
        this.accessGuard = Objects.requireNonNull(accessGuard);
        this.intake = Objects.requireNonNull(intake);
        this.validator = Objects.requireNonNull(validator);
        this.acceptService = Objects.requireNonNull(acceptService);
        this.buildProperties = Objects.requireNonNull(buildProperties);
        this.archiveLimits = Objects.requireNonNull(archiveLimits);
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
        // 构建判定先于内容校验：源码树本来就缺入口，按入口拒会把「该构建」误判成「包不合规」。
        com.scb.dshhub.domain.plugin.build.PluginBuildDecision decision =
                com.scb.dshhub.domain.plugin.build.PluginBuildDecision.decide(
                        pkg.source() == com.scb.dshhub.domain.plugin.submit.PluginSubmitSource.GIT
                                ? com.scb.dshhub.domain.plugin.build.PackageOrigin.GIT
                                : com.scb.dshhub.domain.plugin.build.PackageOrigin.UPLOAD,
                        pkg.entries(), pkg.metadata(), buildProperties.isEnabled(), validator);
        requireBuildable(pkg, decision);
        // 不构建的包按发布包上限再复核一次：解包时用的是更宽的源码上限，不复核等于放宽了产物上限。
        if (!decision.requiresBuild()) {
            requireWithinProductLimits(pkg.entries());
        }
        // 与预览同一条校验：包内容规则只存在一份，预览通过后不会再因为包内容被拒。
        // 构建路径跳过入口检查——构建之后会带入口检查再校一次。
        validator.requireValid(pkg.entries(), pkg.metadata(), !decision.requiresBuild());
        if ((command.expectedSlug() != null && !command.expectedSlug().equals(com.scb.dshhub.domain.plugin.validation.PluginSlugRules.fromPackageName(pkg.packageName())))
                || (command.expectedPackageName() != null && !command.expectedPackageName().equals(pkg.packageName()))) {
            throw new DomainBadRequestException("error.badRequest");
        }
        assertWarningsConfirmed(pkg.warnings(), command.confirmedWarnings());
        // 与技能侧同口径：只有会话中的 SUPER_ADMIN 直发，API token 提交仍走普通流程。
        boolean autoPublish = tokenCapabilities == null
                && platformRoles != null && platformRoles.contains("SUPER_ADMIN");
        return acceptService.accept(pkg, command, namespace, visibility, actorId, autoPublish,
                tokenCapabilities, auditContext, decision);
    }

    /**
     * 产物口径的资源复核：条目数、单文件、总量三项，错误码与解包层逐字一致。
     *
     * <p>为什么必须在受理里再算一遍：解包阶段为了看清源码树用了更宽的上限，
     * 而「作者交的其实就是产物」这个结论要到判定之后才知道。少了这一步，
     * 一个 3000 文件的 {@code npm pack} 产物会从改造前被拒变成改造后被接受。
     */
    private void requireWithinProductLimits(List<com.scb.dshhub.domain.shared.validation.PackageEntry> entries) {
        long total = 0L;
        int count = 0;
        for (com.scb.dshhub.domain.shared.validation.PackageEntry entry : entries) {
            count++;
            if (count > archiveLimits.maxEntries()) {
                throw limitExceeded("maxEntries", archiveLimits.maxEntries(), count);
            }
            if (entry.size() > archiveLimits.maxEntryBytes()) {
                throw new DomainBadRequestException("plugin.error.archiveTooLarge",
                        "PLUGIN_ARCHIVE_TOO_LARGE",
                        Map.of("actualBytes", entry.size(), "limitBytes", archiveLimits.maxEntryBytes()));
            }
            total += entry.size();
            if (total > archiveLimits.maxUncompressedBytes()) {
                throw limitExceeded("maxUncompressedBytes", archiveLimits.maxUncompressedBytes(), total);
            }
        }
    }

    private static DomainBadRequestException limitExceeded(String limit, long limitValue, long actualValue) {
        return new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded",
                "PLUGIN_ARCHIVE_LIMIT_EXCEEDED",
                Map.of("limit", limit, "limitValue", limitValue, "actualValue", actualValue));
    }

    /**
     * 判定为「构建不出来」时当场 400，并说清缺哪个入口、要跑什么命令。
     *
     * <p>这是这次改造里对作者体验最直接的一条：改造前源码包能一路受理进 {@code SCANNING}，
     * 然后在扫描阶段因为「主入口读不到」失败，作者要等一个恢复窗口才知道原因。
     */
    private void requireBuildable(PluginPackageIntakeService.Prepared pkg,
                                  com.scb.dshhub.domain.plugin.build.PluginBuildDecision decision) {
        if (!decision.isUnbuildable()) {
            return;
        }
        StringBuilder detail = new StringBuilder();
        if (decision.entryPath() != null) {
            detail.append("the declared entry ").append(decision.entryPath()).append(" is missing");
        } else {
            detail.append("this package needs a build that the server cannot run");
        }
        if (decision.reason() == com.scb.dshhub.domain.plugin.build.PluginBuildDecision.Reason.BUILD_DISABLED) {
            detail.append(", and server-side build is disabled");
        } else if (decision.packageManager() != null) {
            detail.append(", and ").append(decision.packageManager().unsupportedHint());
        } else {
            detail.append(", and package.json declares no build script");
        }
        // 单句英文细节 + 本地化前缀：与 error.plugin.publish.package.invalid 同一形态，
        // 不在 Java 里拼中文，也不把错误标识符摊到界面上。
        throw new DomainBadRequestException("plugin.error.publish.buildRequired", detail.toString());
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
