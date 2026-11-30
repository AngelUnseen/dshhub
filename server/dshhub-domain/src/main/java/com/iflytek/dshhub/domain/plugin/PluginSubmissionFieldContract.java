package com.iflytek.dshhub.domain.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Git / npm 提交的用户输入字段冻结契约（tasks.md T01 回归保护 8、9；激活任务 T04 / T14 / T03）。
 *
 * <p>即使请求绕过 UI，服务端也必须拒绝这些字段；前端每种来源只渲染一个输入框。
 * 前后端共用同一份清单，防止两侧字段形状各自漂移。
 */
public final class PluginSubmissionFieldContract {

    public static final List<String> GIT_ALLOWED_INPUT_FIELDS = List.of("repositoryUrl");
    public static final List<String> NPM_ALLOWED_INPUT_FIELDS = List.of("packageName");

    public static final Set<String> GIT_FORBIDDEN_PAYLOAD_FIELDS = Set.of(
            "path", "ref", "tag", "commit", "username", "password", "token", "credential", "credentials");
    public static final Set<String> NPM_FORBIDDEN_PAYLOAD_FIELDS = Set.of(
            "version", "ref", "tag", "username", "password", "token", "credential", "credentials");

    public static final String GIT_FIELD_ERROR_CODE = "PLUGIN_GIT_FIELD_NOT_SUPPORTED";
    public static final String NPM_VERSION_ERROR_CODE = "PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED";

    private PluginSubmissionFieldContract() {
    }

        /** 返回用户载荷中实际出现的禁用字段名。 */
    public static List<String> findUnsupportedFields(String source, Map<String, Object> payload) {
        Set<String> forbidden = "git".equals(source)
                ? GIT_FORBIDDEN_PAYLOAD_FIELDS
                : NPM_FORBIDDEN_PAYLOAD_FIELDS;
        List<String> found = new ArrayList<>();
        for (String field : forbidden) {
            if (payload.containsKey(field)) {
                found.add(field);
            }
        }
        found.sort(String::compareTo);
        return found;
    }
}
