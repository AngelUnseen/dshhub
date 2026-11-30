package com.iflytek.dshhub.domain.plugin;

/**
 * {@link PluginVisibilityPolicy} 输出的 i18n key。放在 domain 层，保证六处调用方
 * 使用同一组稳定键；zh/en/ko/ru 四语言文件已经携带这些键。
 */
public final class PluginVisibilityI18nKeys {

    public static final String STATUS_LISTED = "plugin.visibility.status.listed";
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
