package com.scb.dshhub.domain.plugin.submit;

import com.scb.dshhub.domain.plugin.PluginVisibility;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * {@code plugin_version.source_payload} 的键与读写契约（DDL §6.2 列注释）。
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
    /** Git 版本指纹：同步受理时冻结，后续物化复用。分支不记——默认分支的 HEAD 就是唯一入口。 */
    public static final String GIT_COMMIT = "gitCommit";
    public static final String GIT_RESOLVED_AT = "gitResolvedAt";
    /** 门户填写的展示信息（展示名 / 简介 / 概览）；缺这个键表示全部沿用包内自带值。 */
    public static final String PRESENTATION = "presentation";
    /**
     * 服务端构建的事实：为什么构建、用哪个包管理器、构建了多久、产物指纹。
     *
     * <p>它不是「构建配置」而是**本次构建的过程记录**，和 {@link #GIT_COMMIT} 同性质：
     * 受理时写下判定结果，构建成功后由 worker 补齐耗时与产物摘要。审核页与事后对账都读这一份。
     */
    public static final String BUILD = "build";

    private PluginSubmitPayload() {
    }

    /**
     * 记下用户在发布页填写的展示信息。
     *
     * <p>它必须活在 {@code source_payload} 里而不是直接写进 {@code parsed_metadata_json}：
     * 后者在扫描完成时才首次落库，受理阶段写进去会被扫描结果覆盖。等到快照落库时再由
     * {@code PluginVersionStateService} 把它合并成 override。
     *
     * <p>三项全空时原样返回，避免给每一版都塞一个空对象。
     */
    public static Map<String, Object> withPresentation(Map<String, Object> payload,
                                                       String displayName, String shortDescription,
                                                       String overview) {
        if (displayName == null && shortDescription == null && overview == null) {
            return payload;
        }
        Map<String, Object> updated = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
        Map<String, Object> presentation = new LinkedHashMap<>();
        if (displayName != null) {
            presentation.put("displayName", displayName);
        }
        if (shortDescription != null) {
            presentation.put("shortDescription", shortDescription);
        }
        if (overview != null) {
            presentation.put("overview", overview);
        }
        updated.put(PRESENTATION, presentation);
        return updated;
    }

    /** 读回门户填写的展示信息；没有填写时为空 map。 */
    @SuppressWarnings("unchecked")
    public static Map<String, String> presentation(Map<String, Object> payload) {
        if (payload == null || !(payload.get(PRESENTATION) instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, String> values = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (value instanceof String text && !text.isBlank()) {
                values.put(String.valueOf(key), text);
            }
        });
        return Map.copyOf(values);
    }

    /**
     * 写入本书构建的过程记录。
     *
     * <p>受理时 {@code packageName} 必须一起写进来：{@code archive} / {@code git} 两种来源的
     * 载荷里没有包名，而 worker 调构建器需要它（构建产物也要按它核对坐标）。
     *
     * @return 新 map；{@code payload} 为 null 时也返回可写的新 map
     */
    public static Map<String, Object> withBuild(Map<String, Object> payload, Map<String, Object> build) {
        if (build == null || build.isEmpty()) {
            return payload;
        }
        Map<String, Object> updated = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
        updated.put(BUILD, new LinkedHashMap<>(build));
        return updated;
    }

    /** 读回构建记录；没有（{@code NO_BUILD} 或改造前的版本）时为空 map。返回的是可变副本。 */
    public static Map<String, Object> build(Map<String, Object> payload) {
        if (payload == null || !(payload.get(BUILD) instanceof Map<?, ?> raw)) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> values = new LinkedHashMap<>();
        raw.forEach((key, value) -> values.put(String.valueOf(key), value));
        return values;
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

    /** git 来源快照的基础字段；受理服务随后写入冻结的 Git 指纹。 */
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
    public static Map<String, Object> withGitRef(Map<String, Object> payload,
                                                 String commit, Instant resolvedAt) {
        if (commit == null || commit.isBlank()) {
            throw new IllegalArgumentException("commit must not be blank");
        }
        if (resolvedAt == null) {
            throw new IllegalArgumentException("resolvedAt must not be null");
        }
        Map<String, Object> updated = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
        updated.put(GIT_COMMIT, commit);
        updated.put(GIT_RESOLVED_AT, resolvedAt.toString());
        return updated;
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
     * 提交时选定的可见范围。{@code plugin_version} 没有 visibility 列，因此它是快照的一部分；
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
