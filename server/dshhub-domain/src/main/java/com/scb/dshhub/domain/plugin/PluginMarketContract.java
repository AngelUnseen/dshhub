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
 *
 * <p><b>内容键契约 v2</b>：整包与成员文件键补上 {@code pluginId} 段，与技能侧
 * {@code skills/{skillId}/{versionId}/{path}} / {@code packages/{skillId}/{versionId}/bundle.zip}
 * 对齐；原 v1 键（不含 pluginId）只作为存量数据留在 DB 的 {@code tarball_key} /
 * {@code storage_key} 中，读取与删除均以行上记录为准，不做桶内迁移。
 *
 * <p><b>分发键契约 v3</b>：索引对象键从 {@code dsh/index/} 迁到 {@code plugin-index/}
 * （对外 HTTP 路径 {@code /dsh/index.json} 不变）；公开头像对象键与 HTTP 路径一起迁到
 * {@code /plugin-avatars/{pluginId}/{uuid}.{ext}}，与技能侧 {@code skill-avatars/{skillId}/{uuid}.png}
 * 对齐。存量 {@code dsh/index/} 与 {@code dsh/icons/} 对象不迁移，读取与删除仍以 DB 中
 * {@code current_key} / {@code active_avatar_id} 为准；旧图标 HTTP 路径保留兼容读。
 */
public final class PluginMarketContract {

    private PluginMarketContract() {
    }

        /** `lower(hex(sha1(utf8(package_name))))[0:16]`（design §8.2）。 */
    public static final int PLUGIN_KEY_HEX_LENGTH = 16;

    public static final int PLUGIN_INDEX_FORMAT = 1;
    public static final String INDEX_OBJECT_KEY_PREFIX = "plugin-index/";
    public static final String INDEX_OBJECT_KEY_SUFFIX = ".json";
    public static final int INDEX_GENERATION_DIGITS = 10;
    public static final String INDEX_POINTER_KEY = "plugin-index/current.json";

    /** 公开头像对象键前缀，与 HTTP 路径前缀一致：`plugin-avatars/{pluginId}/{uuid}.{ext}`。 */
    public static final String AVATAR_KEY_PREFIX = "plugin-avatars/";
    public static final String AVATAR_PATH_PREFIX = "/plugin-avatars/";
    /** 存量公开图标对象键前缀：只用于兼容读取，不再新写。 */
    public static final String LEGACY_ICON_KEY_PREFIX = "dsh/icons/";

    /** 整包对象键前缀：`plugin-packages/{pluginId}/{versionId}/package.tgz`。 */
    public static final String PACKAGE_KEY_PREFIX = "plugin-packages/";
    public static final String PACKAGE_KEY_SUFFIX = "/package.tgz";

    /**
     * 成员文件对象键前缀：`plugins/{pluginId}/{versionId}/{path}`。
     *
     * <p>与 {@link #PACKAGE_KEY_PREFIX} 分开，是因为两者可能包含同名成员
     * （包内真的有 {@code package.tgz} 时不能与整包撞键）。
     *
     * <p>键带 {@code pluginId} 与技能侧对齐，桶内可直接看出归属；删除仍按
     * {@code plugin_file.storage_key} 逐条收集，不做前缀扫描。
     */
    public static final String FILE_KEY_PREFIX = "plugins/";

        /** 指针对象的协议字段顺序（design §8.3），顺序不可调整。 */
    public static final List<String> INDEX_POINTER_FIELDS = List.of(
            "format", "gen", "key", "sha256", "size", "builtAt", "previous");

    public static final Set<String> ICON_EXTENSIONS = Set.of("svg", "png", "jpg", "webp");

    /** 新头像对象键转索引相对路径的前缀：相对 {@code /dsh/index.json} 解析到 {@code /plugin-avatars/}。 */
    public static final String AVATAR_INDEX_RELATIVE_PREFIX = "../";

    /** 存量图标在索引里的相对路径前缀（与 {@code /dsh/index.json} 同级解析）。 */
    public static final String LEGACY_ICON_RELATIVE_PREFIX = "icons/";

    private static final java.util.regex.Pattern AVATAR_UUID =
            java.util.regex.Pattern.compile("^[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$");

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
     * {@code /dsh/index.json} 的缓存头默认值（design §7.1）。
     *
     * <p>默认 {@code max-age=300}；部署可通过 {@code dshhub.plugin.index.max-age} 调整
     * （调大等于同步放宽生效时间）。
     */
    public static final int INDEX_CACHE_MAX_AGE_SECONDS = 300;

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

        /** design §7.4.1 A–F 族的同步错误码（原 51 条 + 后补若干条，见各处注释）。 */
    public static final Set<String> SYNCHRONOUS_ERROR_CODES = Set.of(
            "PLUGIN_VALIDATION_PACKAGE_JSON_MISSING",
            "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID",
            "PLUGIN_VALIDATION_BUNDLE_DECL_MISSING",
            // 已无生产方：不再固定要求根目录 `cordis.patch.yml`，补丁文件缺失只并入
            // `error.plugin.publish.package.invalid` 的原因文本。保留是为了不撕裂冻结的错误码族
            // （前端码表与已发布客户端仍按此码取文案），不要在新代码里再抛它。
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
            // 服务端构建（V10003 起）：状态不允许重试构建 / 这个包根本构建不出来。
            "PLUGIN_CONFLICT_BUILD_NOT_RETRYABLE",
            "PLUGIN_PACKAGE_BUILD_REQUIRED",
            // 上传通道只收 npm pack 产出的 tarball：作者交 .zip 时该说的是「换个格式」，
            // 不是 `PLUGIN_ARCHIVE_UNSAFE` 的「包含不安全的路径或链接」——那会让作者去查一个
            // 根本不存在的问题。两者都是 400，但下一步动作完全不同，所以不复用。
            "PLUGIN_PACKAGE_TGZ_REQUIRED",
            "PLUGIN_CONFLICT_PUBLISH_ARTIFACT_MISSING",
            "PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH",
            "PLUGIN_CONFLICT_BUMP_VERSION",
            "PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING",
            // 两段式发布：确认项仍然是「预检提示」，其余 5 条键校验随预检存储一并下线。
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
                // （即同步 53 条与异步 3 条）。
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

        /** 生成版本化索引对象键 `plugin-index/v{gen:010d}.json`。 */
    public static String indexObjectKey(long gen) {
        if (gen < 0) {
            throw new IllegalArgumentException("gen must not be negative");
        }
        return INDEX_OBJECT_KEY_PREFIX + "v" + String.format("%010d", gen) + INDEX_OBJECT_KEY_SUFFIX;
    }

    /**
     * 生成公开头像对象键 `plugin-avatars/{pluginId}/{uuid}.{ext}`。
     *
     * <p>与技能侧 `skill-avatars/{skillId}/{uuid}.png` 同构：HTTP 路径与对象键一致，
     * 桶内可直接看出归属；替换只切 {@code plugin.active_avatar_id}，不覆写旧对象。
     */
    public static String avatarObjectKey(Long pluginId, String uuid, String extension) {
        if (uuid == null || !AVATAR_UUID.matcher(uuid).matches()) {
            throw new IllegalArgumentException("avatar uuid must be a canonical UUID string");
        }
        if (!ICON_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("unsupported icon extension: " + extension);
        }
        return AVATAR_KEY_PREFIX + requireId(pluginId, "pluginId") + "/" + uuid + "." + extension;
    }

    /** 由公开头像 HTTP 路径参数还原对象键；非法形状抛 {@link IllegalArgumentException}。 */
    public static String avatarObjectKeyFromPath(Long pluginId, String file) {
        requireId(pluginId, "pluginId");
        if (file == null) {
            throw new IllegalArgumentException("avatar file must not be null");
        }
        int dot = file.lastIndexOf('.');
        if (dot < 0 || !AVATAR_UUID.matcher(file.substring(0, dot)).matches()
                || !ICON_EXTENSIONS.contains(file.substring(dot + 1))) {
            throw new IllegalArgumentException("avatar file must be {uuid}.{ext}");
        }
        return AVATAR_KEY_PREFIX + pluginId + "/" + file;
    }

    /**
     * 图标 contentType → 对象键扩展名，只接受 svg / png / jpg / webp。
     *
     * <p>扩展名取实际字节类型而不是文件名或声明，避免 PNG 改名成 `.svg` 混进索引。
     */
    public static String iconExtension(String contentType) {
        if (contentType == null) {
            throw new IllegalArgumentException("icon contentType must not be null");
        }
        return switch (contentType.toLowerCase(java.util.Locale.ROOT)) {
            case "image/svg+xml" -> "svg";
            case "image/png" -> "png";
            case "image/jpeg", "image/jpg" -> "jpg";
            case "image/webp" -> "webp";
            default -> throw new IllegalArgumentException("unsupported icon contentType: " + contentType);
        };
    }

    /**
     * 为一次头像发布生成新的不可变对象键 `plugin-avatars/{pluginId}/{uuid}.{ext}`。
     *
     * <p>与技能侧 `skill-avatars/{skillId}/{uuid}.png` 同一语义：替换头像只换对象、不覆写旧对象，
     * 数据库事务失败时可以安全删掉新对象而不影响当前生效头像。
     */
    public static String newAvatarObjectKey(Long pluginId, String contentType) {
        return avatarObjectKey(pluginId, java.util.UUID.randomUUID().toString(), iconExtension(contentType));
    }

    /** 生成整包对象键 `plugin-packages/{pluginId}/{versionId}/package.tgz`。 */
    public static String tarballObjectKey(Long pluginId, Long versionId) {
        return PACKAGE_KEY_PREFIX + requireId(pluginId, "pluginId") + "/"
                + requireId(versionId, "versionId") + PACKAGE_KEY_SUFFIX;
    }

    /**
     * 生成成员文件对象键 `plugins/{pluginId}/{versionId}/{path}`。
     *
     * <p>路径由解包器规范化（POSIX 相对路径、无前导斜杠、无 {@code ..} 段），
     * 这里只补最后一道形状校验：越界路径不生成键，而不是生成一个"看着像"的键。
     */
    public static String fileObjectKey(Long pluginId, Long versionId, String path) {
        if (path == null || path.isBlank() || path.startsWith("/")) {
            throw new IllegalArgumentException("plugin file path must be a relative path");
        }
        for (String segment : path.split("/")) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException("plugin file path must not contain empty or dotted segments");
            }
        }
        return FILE_KEY_PREFIX + requireId(pluginId, "pluginId") + "/"
                + requireId(versionId, "versionId") + "/" + path;
    }

    private static String requireId(Long id, String name) {
        if (id == null || id <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return String.valueOf(id);
    }
}
