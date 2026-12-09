package com.scb.dshhub.domain.plugin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Set;

/**
 * 插件市场跨任务冻结值（tasks.md T01，design §16 第 5 条）。
 *
 * <p>这些标识会持久化到对象存储或出现在协议字段中，每个常量都视为不可变：需要改名时
 * 必须升级契约版本，不能就地修改。T01R 只做机械式包名改名，不改变本类任何取值。
 */
public final class PluginMarketContract {

    private PluginMarketContract() {
    }

        /** `lower(hex(sha1(utf8(package_name))))[0:16]`（design §8.2）。 */
    public static final int PLUGIN_KEY_HEX_LENGTH = 16;

    public static final int PLUGIN_INDEX_FORMAT = 1;
    public static final String INDEX_OBJECT_KEY_PREFIX = "dsh/index/";
    public static final String INDEX_OBJECT_KEY_SUFFIX = ".json";
    public static final int INDEX_GENERATION_DIGITS = 10;
    public static final String INDEX_POINTER_KEY = "dsh/index/current.json";
    public static final String ICON_KEY_PREFIX = "dsh/icons/";
    public static final String STAGING_KEY_PREFIX = "plugin/staging/";
    public static final String STAGING_KEY_SUFFIX = "/package.tgz";

    /**
     * 预检对象键前缀（决策定稿 §一）。
     *
     * <p>与 {@link #STAGING_KEY_PREFIX} 是两个不同的命名空间，<b>不可互换</b>：
     * {@code plugin/staging/{versionId}/package.tgz} 是已受理版本的暂存物，
     * {@code plugin/preview/{uuid}/package.tgz} 是尚未受理的预检物。
     * publish 的 fileId 前缀白名单只接受后者——否则一个已存在的版本暂存物
     * 可以被当成自己的预检包发布出去。
     */
    public static final String PREVIEW_KEY_PREFIX = "plugin/preview/";
    public static final String PREVIEW_KEY_SUFFIX = "/package.tgz";

        /** 指针对象的协议字段顺序（design §8.3），顺序不可调整。 */
    public static final List<String> INDEX_POINTER_FIELDS = List.of(
            "format", "gen", "key", "sha256", "size", "builtAt", "previous");

    public static final Set<String> ICON_EXTENSIONS = Set.of("svg", "png", "jpg", "webp");

        /** 索引内 {@code plugins[].icon} 的相对路径前缀（与 {@code /dsh/index.json} 同级解析）。 */
    public static final String ICON_RELATIVE_PREFIX = "icons/";

        /** 图标对象键去掉该前缀后即为索引里的相对路径（{@code dsh/index.json} 与 {@code dsh/icons/} 同级）。 */
    public static final String ICON_OBJECT_KEY_ROOT = "dsh/";

        /** 单次构建的候选项上限（裁决 D5：常量 + 超限 warn，不新增配置键）。 */
    public static final int INDEX_MAX_PLUGINS = 500;

        /** 索引体积上限，默认 32 MiB（design §8.4 第 12 条）。 */
    public static final long INDEX_MAX_BYTES = 32L * 1024 * 1024;

        /** 分发来源探测的整体预算（design §8.1.1：{@code PT20S}）。 */
    public static final java.time.Duration INDEX_PROBE_BUDGET = java.time.Duration.ofSeconds(20);

        /** 分发来源探测的有界并发（design §8.1.1：8）。 */
    public static final int INDEX_PROBE_CONCURRENCY = 8;

        /** 索引指针的强 ETag 形态：{@code "dsh-gen-{gen}"}（design §7.1 / §4.4）。 */
    public static String deriveEtag(long gen) {
        return "\"dsh-gen-" + gen + "\"";
    }

        /**
     * {@code /dsh/index.json} 的缓存头（design §7.1）。
     *
     * <p>默认 {@code max-age=60}，与 §8.3「发布后 ≤60s + ε 生效」的时延预算一致；
     * 部署可通过 {@code dshhub.plugin.market.index-max-age} 放宽（调大等于同步放宽生效时间）。
     */
    public static final int INDEX_CACHE_MAX_AGE_SECONDS = 60;

    /** 按 max-age 生成索引缓存头；{@code <= 0} 视为使用默认值。 */
    public static String indexCacheControl(int maxAgeSeconds) {
        int effective = maxAgeSeconds <= 0 ? INDEX_CACHE_MAX_AGE_SECONDS : maxAgeSeconds;
        return "public, max-age=" + effective;
    }

        /** 安装文档的缓存头（design §7.1 / §4.5）。 */
    public static final String INSTALL_DOC_CACHE_CONTROL = "public, max-age=60";

        /** 图标的缓存头（design §7.1）。 */
    public static final String ICON_CACHE_CONTROL = "no-cache";

        /** {@code /dsh} 前缀：该前缀下任何响应都不得是 3xx（design §4.4 硬约束）。 */
    public static final String DSH_PATH_PREFIX = "/dsh";

        /** 安装文档路径前缀。 */
    public static final String INSTALL_DOC_PATH_PREFIX = "/dsh/install/";

        /** 索引文档路径。 */
    public static final String INDEX_DOC_PATH = "/dsh/index.json";

        /** design §7.4.1 A–F 族的同步错误码（原 51 条 + 后补 `PLUGIN_VALIDATION_BUNDLE_PATCH_MISSING`）。 */
    public static final Set<String> SYNCHRONOUS_ERROR_CODES = Set.of(
            "PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
            "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID",
            "PLUGIN_VALIDATION_BUNDLE_DECL_MISSING",
            "PLUGIN_VALIDATION_BUNDLE_PATCH_MISSING",
            "PLUGIN_VALIDATION_ICON_INVALID",
            "PLUGIN_VALIDATION_NAME_MISMATCH",
            "PLUGIN_VALIDATION_VERSION_MISMATCH",
            "PLUGIN_VALIDATION_REPORT_DETAILS_REQUIRED",
            "PLUGIN_VALIDATION_VISIBILITY_INVALID",
            "PLUGIN_CONFLICT_VERSION_EXISTS",
            "PLUGIN_CONFLICT_PACKAGE_NAME_TAKEN",
            "PLUGIN_CONFLICT_PACKAGE_NAME_ARCHIVED",
            "PLUGIN_CONFLICT_SUBMISSION_IN_FLIGHT",
            "PLUGIN_CONFLICT_VERSION_NOT_YANKABLE",
            "PLUGIN_CONFLICT_VERSION_NOT_REVIEWABLE",
            "PLUGIN_CONFLICT_PUBLISH_NOT_RETRYABLE",
            "PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING",
            "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH",
            "PLUGIN_CONFLICT_BUMP_VERSION",
            "PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING",
            // 两段式发布（决策定稿 §四）：fileId 五条校验的 400 族，加撤销与确认两条。
            "PLUGIN_PREVIEW_KEY_INVALID",
            "PLUGIN_PREVIEW_NOT_FOUND",
            "PLUGIN_PREVIEW_OWNERSHIP_MISMATCH",
            "PLUGIN_PREVIEW_EXPIRED",
            "PLUGIN_PREVIEW_REFERENCED",
            "PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED",
            "PLUGIN_GIT_FIELD_NOT_SUPPORTED",
            "PLUGIN_GIT_HOST_NOT_ALLOWED",
            "PLUGIN_GIT_UNREACHABLE",
            "PLUGIN_GIT_AUTH_FAILED",
            "PLUGIN_GIT_REPO_NOT_FOUND",
            "PLUGIN_GIT_DEFAULT_BRANCH_MISSING",
            "PLUGIN_GIT_COMMIT_UNRESOLVED",
            "PLUGIN_GIT_PACKAGE_NOT_FOUND",
            "PLUGIN_NPM_VERSION_FIELD_NOT_SUPPORTED",
            "PLUGIN_NPM_PACKAGE_NOT_FOUND",
            "PLUGIN_NPM_UNAUTHORIZED",
            "PLUGIN_NPM_REGISTRY_UNREACHABLE",
            "PLUGIN_NPM_PRERELEASE_ONLY",
            "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED",
            "PLUGIN_ARCHIVE_TOO_LARGE",
            "PLUGIN_ARCHIVE_UNSAFE",
            "PLUGIN_ARCHIVE_LIMIT_EXCEEDED",
            "PLUGIN_FILE_SUBMISSION_NOT_FOUND",
            "PLUGIN_FILE_PATH_INVALID",
            "PLUGIN_FILE_NOT_FOUND",
            "PLUGIN_FILE_TOO_LARGE",
            "PLUGIN_FILE_PACKAGE_PURGED",
            "PLUGIN_FILE_BROWSE_DISABLED",
            "PLUGIN_AUTH_UNAUTHENTICATED",
            "PLUGIN_AUTH_NO_PERMISSION",
            "PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED",
            "PLUGIN_RATE_SUBMIT_LIMITED",
            "PLUGIN_RATE_REPORT_LIMITED",
            "PLUGIN_RATE_SCAN_LIMITED");

        /** 3 条异步扫描终态错误码（design §7.4.1）。 */
    public static final Set<String> ASYNC_SCAN_ERROR_CODES = Set.of(
            "PLUGIN_SCAN_RED_LINE", "PLUGIN_SCAN_FAILED", "PLUGIN_SCAN_INVALID_REPORT");

    public static final Set<String> ALL_ERROR_CODES;

    static {
                // 用静态块构造，显式区分“对外发布的不可变集合”与上面两份冻结源快照
                // （即同步 51 条与异步 3 条）。
        java.util.Set<String> all = new java.util.HashSet<>(SYNCHRONOUS_ERROR_CODES);
        all.addAll(ASYNC_SCAN_ERROR_CODES);
        ALL_ERROR_CODES = Set.copyOf(all);
    }

        /** 由包名计算稳定的 pluginKey（16 位小写十六进制）。 */
    public static String pluginKey(String packageName) {
        if (packageName == null || packageName.isEmpty()) {
            throw new IllegalArgumentException("packageName must not be blank");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] hash = digest.digest(packageName.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(String.format("%02x", value & 0xff));
            }
            return hex.substring(0, PLUGIN_KEY_HEX_LENGTH);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is required by the pluginKey contract", e);
        }
    }

        /** 生成版本化索引对象键 `dsh/index/v{gen:010d}.json`。 */
    public static String indexObjectKey(long gen) {
        if (gen < 0) {
            throw new IllegalArgumentException("gen must not be negative");
        }
        return INDEX_OBJECT_KEY_PREFIX + "v" + String.format("%010d", gen) + INDEX_OBJECT_KEY_SUFFIX;
    }

        /** 生成图标对象键 `dsh/icons/{pluginKey}.{ext}`。 */
    public static String iconObjectKey(String pluginKey, String extension) {
        if (!pluginKey.matches("[0-9a-f]{16}")) {
            throw new IllegalArgumentException("pluginKey must be 16 lowercase hex characters");
        }
        if (!ICON_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("unsupported icon extension: " + extension);
        }
        return ICON_KEY_PREFIX + pluginKey + "." + extension;
    }

    /** 生成暂存包对象键 `plugin/staging/{versionId}/package.tgz`。 */
    public static String stagingObjectKey(String versionId) {
        if (versionId == null || !versionId.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("unsupported versionId");
        }
        return STAGING_KEY_PREFIX + versionId + STAGING_KEY_SUFFIX;
    }

    /** 预检键里的 uuid 段必须是小写 UUID：只有这个形状才可能被路径穿越或前缀混淆。 */
    private static final java.util.regex.Pattern PREVIEW_UUID =
            java.util.regex.Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    /** 生成预检对象键 `plugin/preview/{uuid}/package.tgz`。 */
    public static String previewObjectKey(String uuid) {
        if (uuid == null || !PREVIEW_UUID.matcher(uuid).matches()) {
            throw new IllegalArgumentException("unsupported preview uuid");
        }
        return PREVIEW_KEY_PREFIX + uuid + PREVIEW_KEY_SUFFIX;
    }

    /**
     * 判断一个客户端回传的 fileId 是否是形态合法的预检键。
     *
     * <p>这里是<b>形态</b>校验，不是授权校验：命中只说明它长得像预检键，
     * 是否属于当前用户与路径空间必须再查 {@code plugin_preview}（决策定稿 §四）。
     */
    public static boolean isPreviewObjectKey(String key) {
        if (key == null || !key.startsWith(PREVIEW_KEY_PREFIX) || !key.endsWith(PREVIEW_KEY_SUFFIX)) {
            return false;
        }
        String uuid = key.substring(PREVIEW_KEY_PREFIX.length(),
                key.length() - PREVIEW_KEY_SUFFIX.length());
        return PREVIEW_UUID.matcher(uuid).matches();
    }
}
