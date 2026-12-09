package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.namespace.NamespaceStatus;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * 插件提交的准入守卫：preview 与 publish 必须过同一份判定。
 *
 * <p>判定口径与技能侧 {@code SkillPublishService} 一致：可信身份是空间成员，且空间未被
 * 冻结/归档。团队空间允许提交，版本落为 {@code DRAFT}，后续由扫描与人工审核决定能否上架；
 * 这里不再做「分期开关」级别的前置拒绝。
 *
 * <p>入口是否展示由登录态决定（前端与技能市场一致），服务端只守真实的写权限，
 * 不向未登录或匿名请求暴露任何能力表端点。
 */
@Service
public class PluginPublishAccessGuard {

    private final NamespaceRepository namespaces;

    public PluginPublishAccessGuard(NamespaceRepository namespaces) {
        this.namespaces = Objects.requireNonNull(namespaces);
    }

    /**
     * 解析目标空间并完成成员/生命周期校验，返回可用于写入命名空间 ID 的实体。
     *
     * @throws DomainBadRequestException 空间 slug 缺失或空间冻结/归档
     * @throws DomainForbiddenException  无可信身份或不是空间成员
     */
    public Namespace requireWritableNamespace(String namespaceSlug, String actorId,
                                              Map<Long, NamespaceRole> namespaceRoles) {
        if (actorId == null || actorId.isBlank()) {
            throw new DomainForbiddenException("plugin.error.noPermission");
        }
        Namespace namespace = requireNamespace(namespaceSlug);
        if (namespaceRoles == null || !namespaceRoles.containsKey(namespace.getId())) {
            throw new DomainForbiddenException("plugin.error.noPermission");
        }
        assertNamespaceWritable(namespace);
        return namespace;
    }

    private Namespace requireNamespace(String namespaceSlug) {
        if (namespaceSlug == null || namespaceSlug.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        return namespaces.findBySlug(namespaceSlug)
                .orElseThrow(() -> new DomainForbiddenException("plugin.error.noPermission"));
    }

    /** 与技能侧同口径：只有冻结/归档不可写，其余状态交给后续发布流程判定。 */
    private void assertNamespaceWritable(Namespace namespace) {
        NamespaceStatus status = namespace.getStatus();
        if (status == NamespaceStatus.FROZEN) {
            throw new DomainBadRequestException("error.namespace.frozen", namespace.getSlug());
        }
        if (status == NamespaceStatus.ARCHIVED) {
            throw new DomainBadRequestException("error.namespace.archived", namespace.getSlug());
        }
    }
}
