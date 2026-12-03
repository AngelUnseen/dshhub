package com.scb.dshhub.domain.plugin.submit;

import com.scb.dshhub.domain.plugin.PluginVisibility;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * {@code plugin_submission.source_payload} 的键与读写契约（DDL §6.2 列注释）。
 *
 * <p>npm 的 {@code resolvedVersion} 是"提交那一刻冻结的版本"，此后 materialize / scan / publish /
 * upsertVersion / 索引组装全程读这一个值，<b>任何阶段都不再调 {@code resolveLatest}</b>。
 * 键名集中在这里，避免各处字符串字面量漂移。
 *
 * <p>载荷里不允许出现任何凭据：只记录包名、冻结版本、冻结时刻、上传文件名与仓库地址。
 */
public final class PluginSubmitPayload {

    public static final String PACKAGE_NAME = "packageName";
    public static final String RESOLVED_VERSION = "resolvedVersion";
    public static final String RESOLVED_AT = "resolvedAt";
    public static final String FILE_NAME = "fileName";
    public static final String REPOSITORY_URL = "url";
    public static final String VISIBILITY = "visibility";
    /** Git 版本指纹（design §3.4.1）：提交时刻冻结，异步阶段解析后写回快照。 */
    public static final String GIT_BRANCH = "gitBranch";
    public static final String GIT_COMMIT = "gitCommit";
    public static final String GIT_RESOLVED_AT = "gitResolvedAt";

    private PluginSubmitPayload() {
    }

    /** npm 来源快照：冻结的版本与冻结时刻。 */
    public static Map<String, Object> npm(String packageName, String resolvedVersion, Instant resolvedAt,
                                          PluginVisibility visibility) {
        if (packageName == null || packageName.isBlank()) {
            throw new IllegalArgumentException("packageName must not be blank");
        }
        if (resolvedVersion == null || resolvedVersion.isBlank()) {
            throw new IllegalArgumentException("resolvedVersion must not be blank");
        }
        if (resolvedAt == null) {
            throw new IllegalArgumentException("resolvedAt must not be null");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(PACKAGE_NAME, packageName);
        payload.put(RESOLVED_VERSION, resolvedVersion);
        payload.put(RESOLVED_AT, resolvedAt.toString());
        payload.put(VISIBILITY, requireVisibility(visibility).name());
        return payload;
    }

    /** zip / folder 来源快照：只记文件名，不记任何临时路径。 */
    public static Map<String, Object> archive(String fileName, PluginVisibility visibility) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(FILE_NAME, fileName == null ? "" : fileName);
        payload.put(VISIBILITY, requireVisibility(visibility).name());
        return payload;
    }

    /** git 来源快照：只记仓库地址（commit / branch / resolved_at 在异步阶段解析后落版本行）。 */
    public static Map<String, Object> git(String repositoryUrl, PluginVisibility visibility) {
        if (repositoryUrl == null || repositoryUrl.isBlank()) {
            throw new IllegalArgumentException("repositoryUrl must not be blank");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(REPOSITORY_URL, repositoryUrl);
        payload.put(VISIBILITY, requireVisibility(visibility).name());
        return payload;
    }

    /** 写回 Git 版本指纹；返回的 map 不可变，避免后续阶段偷改。 */
    public static Map<String, Object> withGitRef(Map<String, Object> payload, String branch,
                                                 String commit, Instant resolvedAt) {
        if (branch == null || branch.isBlank()) {
            throw new IllegalArgumentException("branch must not be blank");
        }
        if (commit == null || commit.isBlank()) {
            throw new IllegalArgumentException("commit must not be blank");
        }
        if (resolvedAt == null) {
            throw new IllegalArgumentException("resolvedAt must not be null");
        }
        Map<String, Object> updated = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
        updated.put(GIT_BRANCH, branch);
        updated.put(GIT_COMMIT, commit);
        updated.put(GIT_RESOLVED_AT, resolvedAt.toString());
        return updated;
    }

    public static Optional<String> gitBranch(Map<String, Object> payload) {
        return readString(payload, GIT_BRANCH);
    }

    public static Optional<String> gitCommit(Map<String, Object> payload) {
        return readString(payload, GIT_COMMIT);
    }

    public static Optional<Instant> gitResolvedAt(Map<String, Object> payload) {
        return readString(payload, GIT_RESOLVED_AT).map(value -> {
            try {
                return Instant.parse(value);
            } catch (DateTimeParseException e) {
                throw new IllegalStateException("corrupted source_payload." + GIT_RESOLVED_AT, e);
            }
        });
    }

    /**
     * 提交时选定的可见范围。{@code plugin_submission} 没有 visibility 列，因此它是快照的一部分；
     * 缺失即视为损坏（绝不兜底成 PUBLIC）。
     */
    public static Optional<PluginVisibility> visibility(Map<String, Object> payload) {
        return readString(payload, VISIBILITY).map(value -> {
            for (PluginVisibility candidate : PluginVisibility.values()) {
                if (candidate.name().equals(value)) {
                    return candidate;
                }
            }
            throw new IllegalStateException("corrupted source_payload." + VISIBILITY);
        });
    }

    public static Optional<String> resolvedVersion(Map<String, Object> payload) {
        return readString(payload, RESOLVED_VERSION);
    }

    public static Optional<Instant> resolvedAt(Map<String, Object> payload) {
        return readString(payload, RESOLVED_AT).map(value -> {
            try {
                return Instant.parse(value);
            } catch (DateTimeParseException e) {
                throw new IllegalStateException("corrupted source_payload." + RESOLVED_AT, e);
            }
        });
    }

    public static Optional<String> packageName(Map<String, Object> payload) {
        return readString(payload, PACKAGE_NAME);
    }

    public static Optional<String> repositoryUrl(Map<String, Object> payload) {
        return readString(payload, REPOSITORY_URL);
    }

    public static Optional<String> fileName(Map<String, Object> payload) {
        return readString(payload, FILE_NAME);
    }

    private static Optional<String> readString(Map<String, Object> payload, String key) {
        if (payload == null) {
            return Optional.empty();
        }
        Object value = payload.get(key);
        if (value == null) {
            return Optional.empty();
        }
        String text = String.valueOf(value);
        return text.isBlank() ? Optional.empty() : Optional.of(text);
    }

    private static PluginVisibility requireVisibility(PluginVisibility visibility) {
        if (visibility == null) {
            throw new IllegalArgumentException("visibility must not be null");
        }
        return visibility;
    }
}
