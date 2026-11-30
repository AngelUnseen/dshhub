package com.iflytek.skillhub.domain.plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Frozen user-supplied field contract for git and npm submissions
 * (tasks.md T01 regressions 8 and 9; activation: T04 / T14 / T03).
 *
 * <p>The server must reject these fields even when a caller bypasses the UI;
 * the frontend renders exactly one input per source. Keeping both sides on
 * this list prevents the two shapes from drifting apart.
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

    /** Returns the forbidden field names present in a user-supplied payload. */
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
