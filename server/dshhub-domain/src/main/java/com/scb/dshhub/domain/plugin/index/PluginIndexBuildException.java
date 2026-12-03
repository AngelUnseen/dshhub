package com.scb.dshhub.domain.plugin.index;

import com.scb.dshhub.domain.plugin.PluginApiException;
import java.util.List;

/**
 * 索引构建失败（强校验任一不通过）。
 *
 * <p>刻意<b>不是</b> {@link PluginApiException}：后者只接受 T01 冻结的 {@code PLUGIN_*} 错误码，
 * 而索引构建失败发生在后台 worker 里，不面向用户（裁决 D10）。调用方只把首条写成
 * {@code plugin_index_state.last_error = V{n}: 中文短语}，指针保持上一版。
 */
public class PluginIndexBuildException extends RuntimeException {

    private final List<IndexValidationError> errors;

    public PluginIndexBuildException(List<IndexValidationError> errors) {
        super(firstPhrase(errors));
        this.errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public PluginIndexBuildException(IndexValidationError error) {
        this(List.of(error));
    }

    public List<IndexValidationError> errors() {
        return errors;
    }

    public String firstErrorPhrase() {
        return errors.isEmpty() ? "索引校验失败" : errors.get(0).toChinesePhrase();
    }

    private static String firstPhrase(List<IndexValidationError> errors) {
        if (errors == null || errors.isEmpty()) {
            return "索引校验失败";
        }
        return errors.get(0).toChinesePhrase();
    }
}
