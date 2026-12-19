package com.scb.dshhub.domain.plugin.service;

/**
 * {@link PluginVisibilityPolicy} 输出的 i18n key。放在 domain 层，保证六处调用方使用同一组稳定键。
 *
 * <p>zh/en/ko/ru 四个语言文件（{@code web/src/i18n/locales} 目录下的四份 JSON）的
 * {@code plugin.visibility} 子树逐键携带这里的 8 个键，由
 * {@code web/src/i18n/plugin-key-parity.test.ts} 断言"四语言都存在、文案非空、且四档状态
 * 文案互不相同"。改这里的常量必须同步四处语言文件：只改 Java 一侧，用户侧状态徽标会渲染成
 * 原始 key，而四档文案被抄成同一句时用户根本分不出自己的插件处在哪一档（PRD §8.4）。
 */
public final class PluginVisibilityI18nKeys {

    public static final String STATUS_PUBLISHED = "plugin.visibility.status.published";
    public static final String STATUS_NAMESPACE_ONLY = "plugin.visibility.status.namespaceOnly";
    public static final String STATUS_PRIVATE = "plugin.visibility.status.private";
    public static final String STATUS_SPACE_PRIVATE = "plugin.visibility.status.spacePrivate";

    public static final String NOTICE_NAMESPACE_ONLY = "plugin.visibility.notice.namespaceOnly";
    public static final String NOTICE_PRIVATE = "plugin.visibility.notice.private";
    public static final String NOTICE_SPACE_PRIVATE = "plugin.visibility.notice.spacePrivate";

    /** 被过滤（未收录）插件的原因文案键；字面量由 PRD §3.4 冻结，不新造状态枚举。 */
    public static final String INDEX_STATUS_NOT_PUBLIC = "plugin.visibility.indexStatus.notPublic";

    private PluginVisibilityI18nKeys() {
    }
}
