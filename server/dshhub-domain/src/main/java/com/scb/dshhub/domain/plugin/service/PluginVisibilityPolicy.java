package com.scb.dshhub.domain.plugin.service;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import java.util.Objects;

/**
 * 可见性的唯一判定入口（PRD §8.4，design §3.1 / §16 S23–S24）。
 *
 * <p>纯函数：无状态、不注入仓储、不发事件。详情页、安装文档、图标、包内文件、
 * 站内列表、索引生成六处必须统一调用它，禁止在调用方重写可见性分支。
 * 非 {@code PUBLIC} 是过滤（{@code inIndex=false}），不是构建失败。
 *
 * <p>四行判定表：
 * <ol>
 *   <li>公开空间 + PUBLIC → 进索引，状态「已上架」</li>
 *   <li>公开空间 + NAMESPACE_ONLY → 过滤，状态「仅命名空间」</li>
 *   <li>任一空间 + PRIVATE → 过滤，状态「私有」</li>
 *   <li>私有空间 + PUBLIC/NAMESPACE_ONLY → 过滤，状态「已通过（仅空间内可见）」</li>
 * </ol>
 */
public final class PluginVisibilityPolicy {

    private PluginVisibilityPolicy() {
    }

    /**
     * 由两个正交维度与调用方算出可见性结论。
     *
     * @param plugin 插件聚合，visibility 必须存在
     * @param namespace 只读的空间公开性投影
     * @param actor 只读的调用方投影
     * @return 六处调用方原样消费的判定结果
     */
    public static VisibilityDecision evaluate(Plugin plugin,
                                              PluginNamespaceContext namespace,
                                              PluginVisibilityActor actor) {
        Objects.requireNonNull(plugin, "plugin must not be null");
        Objects.requireNonNull(namespace, "namespace must not be null");
        Objects.requireNonNull(actor, "actor must not be null");

        PluginVisibility visibility = Objects.requireNonNull(plugin.getVisibility(),
                "plugin visibility must not be null");

        // 判定表第 3 行：任一空间 + PRIVATE 优先于空间公开性维度。
        // PRIVATE 是「仅作者本人」，普通空间成员身份在这里不生效，只有空间治理者才例外。
        if (visibility == PluginVisibility.PRIVATE) {
            return new VisibilityDecision(
                    false,
                    canSeePrivate(actor, plugin, namespace),
                    PluginVisibilityI18nKeys.STATUS_PRIVATE,
                    PluginVisibilityI18nKeys.NOTICE_PRIVATE);
        }

        // 判定表第 4 行：私有空间过滤全部可见范围，PUBLIC 也不例外。
        if (!namespace.isPublic()) {
            return new VisibilityDecision(
                    false,
                    canSeeNamespaceScoped(actor, plugin, namespace),
                    PluginVisibilityI18nKeys.STATUS_SPACE_PRIVATE,
                    PluginVisibilityI18nKeys.NOTICE_SPACE_PRIVATE);
        }

        // 判定表第 2 行：公开空间下的 NAMESPACE_ONLY 不进索引，但空间成员可访问。
        if (visibility == PluginVisibility.NAMESPACE_ONLY) {
            return new VisibilityDecision(
                    false,
                    canSeeNamespaceScoped(actor, plugin, namespace),
                    PluginVisibilityI18nKeys.STATUS_NAMESPACE_ONLY,
                    PluginVisibilityI18nKeys.NOTICE_NAMESPACE_ONLY);
        }

        // 判定表第 1 行：唯一进索引的组合——公开空间 + PUBLIC。
        return new VisibilityDecision(true, true, PluginVisibilityI18nKeys.STATUS_PUBLISHED, null);
    }

    /**
     * PRD §8.4 第 3 行（与技能侧 {@code VisibilityChecker} 的 PRIVATE 分支同口径）：
     * 作者本人、该空间的 OWNER / ADMIN、平台 SUPER_ADMIN 可见；普通空间成员不可见。
     */
    private static boolean canSeePrivate(PluginVisibilityActor actor,
                                         Plugin plugin,
                                         PluginNamespaceContext namespace) {
        return actor.superAdmin()
                || actor.isAuthorOf(plugin)
                || actor.isAdminOf(namespace);
    }

    /** NAMESPACE_ONLY 与私有空间按「空间成员」放行，作者与平台 SUPER_ADMIN 同样可见。 */
    private static boolean canSeeNamespaceScoped(PluginVisibilityActor actor,
                                                 Plugin plugin,
                                                 PluginNamespaceContext namespace) {
        return actor.superAdmin()
                || actor.isAuthorOf(plugin)
                || actor.isMemberOf(namespace);
    }
}
