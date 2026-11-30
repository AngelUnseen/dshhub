package com.iflytek.skillhub.domain.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Regression guards 8 and 9, activation tasks T04 / T14 / T03.
 * Direct API callers must receive the fixed field-rejection codes even when
 * the UI never renders the corresponding inputs.
 */
class PluginSubmissionFieldContractTest {

    @Test
    void gitFormHasExactlyOneAllowedField() {
        assertEquals(List.of("repositoryUrl"), PluginSubmissionFieldContract.GIT_ALLOWED_INPUT_FIELDS);
        assertEquals("PLUGIN_GIT_FIELD_NOT_SUPPORTED", PluginSubmissionFieldContract.GIT_FIELD_ERROR_CODE);
    }

    @Test
    void gitPayloadCarryingSubDirectoryOrCredentialsIsRejected() {
        assertTrue(PluginSubmissionFieldContract.GIT_FORBIDDEN_PAYLOAD_FIELDS.containsAll(
                List.of("path", "ref", "tag", "commit", "token", "credentials")));
        for (String field : PluginSubmissionFieldContract.GIT_FORBIDDEN_PAYLOAD_FIELDS) {
            assertEquals(List.of(field), PluginSubmissionFieldContract.findUnsupportedFields(
                    "git", Map.of("repositoryUrl", "git@example.test/a.git", field, "x")));
        }
        assertTrue(PluginSubmissionFieldContract.findUnsupportedFields(
                "git", Map.of("repositoryUrl", "git@example.test/a.git")).isEmpty());
    }

    @Test
    void npmFormHasExactlyOneAllowedFieldAndVersionIsForbidden() {
        assertEquals(List.of("packageName"), PluginSubmissionFieldContract.NPM_ALLOWED_INPUT_FIELDS);
        assertEquals("PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED", PluginSubmissionFieldContract.NPM_VERSION_ERROR_CODE);
        for (String field : PluginSubmissionFieldContract.NPM_FORBIDDEN_PAYLOAD_FIELDS) {
            assertEquals(List.of(field), PluginSubmissionFieldContract.findUnsupportedFields(
                    "npm", Map.of("packageName", "@team/pkg", field, "x")));
        }
        assertTrue(PluginSubmissionFieldContract.findUnsupportedFields(
                "npm", Map.of("packageName", "@team/pkg")).isEmpty());
    }
}
