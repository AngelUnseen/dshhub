package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.shared.exception.DomainInternalException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import java.util.List;
import java.util.Map;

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

    /** {@code details} 里承载整份校验失败清单的键，供 worker 与测试取回带类型的失败项。 */
    public static final String VIOLATIONS_DETAILS_KEY = "violations";

    /**
     * 把一次构建的全部失败项包成<b>共享</b>领域异常。
     *
     * <p>为什么不再有 {@code PluginIndexBuildException}：构建失败只是一个"服务端自己的产物
     * 没通过校验"的信号，没有任何插件专属语义需要独立的异常类型。失败清单放进
     * {@code details}，用 {@link #violationsOf} 取回，抛出的类型是共享的
     * {@link DomainInternalException}——与技能侧同一家族，不再为插件新造类。
     *
     * <p>{@code errorCode} 刻意不带 {@code PLUGIN_} 前缀：裁决 D10 规定索引构建失败不产生
     * 对外错误码，{@code last_error} 只写 {@code V{n}: 中文短语}。
     */
    public static LocalizedDomainException buildFailure(List<IndexValidationError> errors) {
        List<IndexValidationError> snapshot = errors == null ? List.of() : List.copyOf(errors);
        return new DomainInternalException("plugin.error.indexBuildFailed", "INDEX_BUILD_FAILED",
                Map.of(VIOLATIONS_DETAILS_KEY, snapshot));
    }

    /** 从构建失败异常里取回带类型的失败清单；不是该形态时返回空表，绝不抛错。 */
    public static List<IndexValidationError> violationsOf(LocalizedDomainException failure) {
        if (failure == null) {
            return List.of();
        }
        Object raw = failure.details().get(VIOLATIONS_DETAILS_KEY);
        if (!(raw instanceof List<?> values)) {
            return List.of();
        }
        List<IndexValidationError> violations = new java.util.ArrayList<>(values.size());
        for (Object value : values) {
            if (value instanceof IndexValidationError violation) {
                violations.add(violation);
            }
        }
        return List.copyOf(violations);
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
