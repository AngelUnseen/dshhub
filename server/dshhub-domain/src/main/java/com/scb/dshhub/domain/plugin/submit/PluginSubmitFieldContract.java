package com.scb.dshhub.domain.plugin.submit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Git 提交的用户输入字段冻结契约（T01 回归保护 8 / 9；T04 / T14）。
 *
 * <p>即使请求绕过 UI，服务端也必须拒绝这些字段；前端只渲染一个仓库地址输入框。
 *
 * <p><b>npm 分支已删除</b>：npm 不再是一个提交来源（制品类型 ≠ 提交来源），
 * 「不许带 version」这条规则在 npm 上没有载体了——不存在 npm 请求体可供夹带。
 */
public final class PluginSubmitFieldContract {

    public static final List<String> GIT_ALLOWED_INPUT_FIELDS = List.of("repositoryUrl");

    public static final Set<String> GIT_FORBIDDEN_PAYLOAD_FIELDS = Set.of(
            "path", "ref", "tag", "commit", "username", "password", "token", "credential",
            "credentials");

    public static final String GIT_FIELD_ERROR_CODE = "PLUGIN_GIT_FIELD_NOT_SUPPORTED";

    private PluginSubmitFieldContract() {
    }

    /** 返回 Git 载荷中实际出现的禁用字段名（排序后返回，便于断言与文案拼接）。 */
    public static List<String> findUnsupportedGitFields(Map<String, Object> payload) {
        List<String> found = new ArrayList<>();
        for (String field : GIT_FORBIDDEN_PAYLOAD_FIELDS) {
            if (payload.containsKey(field)) {
                found.add(field);
            }
        }
        found.sort(String::compareTo);
        return found;
    }
}
