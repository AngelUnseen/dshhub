package com.scb.dshhub.domain.plugin.index;

/**
 * 构建期强校验的一条失败记录（design §8.4 的 18 条）。
 *
 * <p>{@code code} 是内部诊断用的稳定短语，**不是**用户可见的 {@code errorCode}：
 * 索引构建失败不产生 {@code PLUGIN_*}（设计裁决 D10），{@code last_error} 只写
 * {@code V{gen}: 中文短语}。
 *
 * @param rule 命中的校验条号（1–18），便于按条排查
 * @param code 稳定的内部短语
 * @param detail 可读细节（包名 / 版本 / 具体字段）
 */
public record IndexValidationError(int rule, String code, String detail) {

    public static final int RULE_JSON_PARSE = 1;
    public static final int RULE_FORMAT = 2;
    public static final int RULE_TITLE_EN = 3;
    public static final int RULE_NAME_UNIQUE = 4;
    public static final int RULE_NAME_PATTERN = 5;
    public static final int RULE_VERSION_SEMVER = 6;
    public static final int RULE_SOURCE_COHERENT = 7;
    public static final int RULE_PUBLISH_TIMESTAMP = 8;
    public static final int RULE_LOCALIZED_TEXT = 9;
    public static final int RULE_ICON_PATH = 10;
    public static final int RULE_NO_NULL = 11;
    public static final int RULE_MAX_BYTES = 12;
    public static final int RULE_HOMEPAGE = 13;
    public static final int RULE_PLUGIN_KEY_UNIQUE = 14;
    public static final int RULE_SHA512_MATCH = 15;
    public static final int RULE_SOURCE_RESOLVED = 16;
    public static final int RULE_NO_UPLOAD_SOURCE = 17;
    /**
     * 第 18 条：标签词表不自洽——{@code categories} 的 id 格式非法 / 重复，
     * 或 {@code plugins[].metadata.category} 引用了词表里没有的 id。
     *
     * <p>为什么必须自己判：官方 parser 对"引用未声明 id"是<b>整份索引拒绝</b>
     * （{@code references undeclared id}），不是跳过该插件。等到 parser 报错时，
     * 全市场的索引都发不出去，且错误信息里没有"是哪一步把标签挂上去的"。
     */
    public static final int RULE_CATEGORY_COHERENT = 18;

    public static IndexValidationError of(int rule, String code, String detail) {
        return new IndexValidationError(rule, code, detail);
    }

    /** {@code last_error} 的中文短语：{@code V{n}: 中文短语}（裁决 D10）。 */
    public String toChinesePhrase() {
        return switch (rule) {
            case RULE_JSON_PARSE -> "索引不是合法 JSON";
            case RULE_FORMAT -> "索引 format 必须为 1";
            case RULE_TITLE_EN -> "索引标题缺少英文文案";
            case RULE_NAME_UNIQUE -> "同一索引内包名重复";
            case RULE_NAME_PATTERN -> "包名不是合法的 npm 包名";
            case RULE_VERSION_SEMVER -> "版本号不是精确 SemVer";
            case RULE_SOURCE_COHERENT -> "分发来源字段不自洽";
            case RULE_PUBLISH_TIMESTAMP -> "上架时间缺失或非法";
            case RULE_LOCALIZED_TEXT -> "多语言文案结构非法";
            case RULE_ICON_PATH -> "图标路径非法";
            case RULE_NO_NULL -> "索引中出现了 null";
            case RULE_MAX_BYTES -> "索引体积超过上限";
            case RULE_HOMEPAGE -> "详情页 URL 非法";
            case RULE_PLUGIN_KEY_UNIQUE -> "同一索引内 pluginKey 重复";
            case RULE_SHA512_MATCH -> "版本指纹与扫描报告不一致";
            case RULE_SOURCE_RESOLVED -> "分发来源无法确定";
            case RULE_NO_UPLOAD_SOURCE -> "索引泄漏了上传方式";
            case RULE_CATEGORY_COHERENT -> "索引标签词表不自洽";
            default -> "索引校验失败";
        };
    }

    @Override
    public String toString() {
        return "V" + rule + ": " + toChinesePhrase() + " (" + code + (detail == null ? "" : ", " + detail) + ")";
    }
}
