package com.scb.dshhub.domain.plugin.submit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 回归保护 8、9，激活任务 T04 / T14。
 * 即使 UI 从不渲染对应输入框，直接调用 API 也必须收到固定的字段拒绝错误码。
 *
 * <p>npm 分支随 npm 提交入口一起删除：制品类型（zip → 代发为 npm）不再等于提交来源，
 * 于是不存在「npm 请求体里夹带 version」这个面。
 */
class PluginSubmitFieldContractTest {

    @Test
    void gitFormHasExactlyOneAllowedField() {
        assertEquals(List.of("repositoryUrl"), PluginSubmitFieldContract.GIT_ALLOWED_INPUT_FIELDS);
        assertEquals("PLUGIN_GIT_FIELD_NOT_SUPPORTED", PluginSubmitFieldContract.GIT_FIELD_ERROR_CODE);
    }

    @Test
    void gitPayloadCarryingSubDirectoryOrCredentialsIsRejected() {
        assertTrue(PluginSubmitFieldContract.GIT_FORBIDDEN_PAYLOAD_FIELDS.containsAll(
                List.of("path", "ref", "tag", "commit", "token", "credentials")));
        for (String field : PluginSubmitFieldContract.GIT_FORBIDDEN_PAYLOAD_FIELDS) {
            assertEquals(List.of(field), PluginSubmitFieldContract.findUnsupportedGitFields(
                    Map.of("repositoryUrl", "git@example.test/a.git", field, "x")));
        }
        assertTrue(PluginSubmitFieldContract.findUnsupportedGitFields(
                Map.of("repositoryUrl", "git@example.test/a.git")).isEmpty());
    }

    @Test
    void multipleForbiddenFieldsAreReportedInStableOrder() {
        assertEquals(List.of("path", "token"),
                PluginSubmitFieldContract.findUnsupportedGitFields(
                        Map.of("token", "x", "path", "sub", "repositoryUrl", "git@example.test/a.git")));
    }
}
