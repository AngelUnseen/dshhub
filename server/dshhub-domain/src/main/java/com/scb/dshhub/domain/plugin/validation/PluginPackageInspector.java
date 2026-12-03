package com.scb.dshhub.domain.plugin.validation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import com.scb.dshhub.domain.plugin.metadata.PluginPackageInspection;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 包内元数据的纯校验规则（design §4.1 / §4.2 关键不变量 6）。
 *
 * <p>本类只做"字节 → 结论"的确定性判断，不碰存储、不碰网络、不抛业务状态迁移，
 * 因此可以被同步受理与异步物化两条路径共用，避免同一份规则写两遍。
 *
 * <p>图标规则：声明了就必须合格——静默丢弃会让作者以为上传成功；
 * 未声明则直接无图标，不报错。
 */
public class PluginPackageInspector {

    /** 图标大小上限 32 KiB（design §4.2 图标校验表）。 */
    public static final int MAX_ICON_BYTES = 32 * 1024;

    /** README 快照上限，避免把整份文档塞进版本行。 */
    public static final int MAX_README_CHARS = 100_000;

    public static final String PACKAGE_JSON_MISSING = "PLUGIN_VALIDATION_PACKAGE_JSON_MISSING";
    public static final String PACKAGE_JSON_INVALID = "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID";
    public static final String BUNDLE_DECL_MISSING = "PLUGIN_VALIDATION_BUNDLE_DECL_MISSING";
    public static final String ICON_INVALID = "PLUGIN_VALIDATION_ICON_INVALID";

    private static final Pattern EXACT_SEMVER = Pattern.compile(
            "^\\d+\\.\\d+\\.\\d+(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?$");
    private static final Pattern NPM_NAME = Pattern.compile(
            "^(?:@[a-z0-9][a-z0-9._-]*/)?[a-z0-9][a-z0-9._-]*$");
    private static final Pattern SVG_EVENT_HANDLER = Pattern.compile(
            "<[a-zA-Z][^>]*\\son[a-zA-Z]+\\s*=");
    private static final Pattern SVG_SCRIPT = Pattern.compile("(?i)<\\s*script");
    private static final Pattern SVG_EXTERNAL_REF = Pattern.compile(
            "(?i)(?:xlink:href|href|src)\\s*=\\s*[\"']\\s*(?:https?:)?//");

    private static final Set<String> ICON_EXTENSIONS = Set.copyOf(PluginMarketContract.ICON_EXTENSIONS);

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 解析 {@code package.json} 并执行同步校验。
     *
     * @throws DomainBadRequestException 缺失/非法/未声明 {@code dsh.bundle}，错误码取自 T01 冻结集合
     */
    public PluginPackageInspection inspectPackageJson(byte[] raw) {
        if (raw == null || raw.length == 0) {
            throw new DomainBadRequestException(PACKAGE_JSON_MISSING);
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(new String(raw, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new DomainBadRequestException(PACKAGE_JSON_INVALID);
        }
        if (root == null || !root.isObject()) {
            throw new DomainBadRequestException(PACKAGE_JSON_INVALID);
        }
        String packageName = textOrNull(root, "name");
        if (packageName == null || !NPM_NAME.matcher(packageName).matches()) {
            throw new DomainBadRequestException(PACKAGE_JSON_INVALID);
        }
        String version = textOrNull(root, "version");
        if (version == null || !isExactSemver(version)) {
            throw new DomainBadRequestException(PACKAGE_JSON_INVALID);
        }
        if (!declaresBundle(root)) {
            throw new DomainBadRequestException(BUNDLE_DECL_MISSING);
        }
        String enginesDsh = root.path("engines").isObject()
                ? textOrNull(root.path("engines"), "dsh")
                : null;
        String iconPath = resolveIconPath(root);
        return new PluginPackageInspection(packageName, version, enginesDsh, null, iconPath);
    }

    /** 精确 SemVer（不接受 range、dist-tag、`^1.2.3`、`latest`）。 */
    public boolean isExactSemver(String version) {
        return version != null && EXACT_SEMVER.matcher(version).matches();
    }

    /** {@code engines.dsh} 只做形态检查：非空且不含范围连接符以外的东西时接受，非法则拒绝。 */
    public boolean validateEnginesDsh(String range) {
        if (range == null || range.isBlank()) {
            return true;
        }
        return range.length() <= 200 && range.chars().noneMatch(Character::isISOControl);
    }

    /** 从 {@code dsh.icon} 或 {@code icon} 取包内相对路径声明。 */
    public String resolveIconPath(JsonNode root) {
        JsonNode dsh = root.path("dsh");
        if (dsh.isObject()) {
            String declared = textOrNull(dsh, "icon");
            if (declared != null && !declared.isBlank()) {
                return declared.trim();
            }
        }
        String fallback = textOrNull(root, "icon");
        return fallback == null || fallback.isBlank() ? null : fallback.trim();
    }

    /**
     * 校验图标字节：大小、魔数类型（不看扩展名）、SVG 附加限制。
     *
     * @param bytes 图标字节；{@code null} 表示未声明或文件缺失
     */
    public PluginPackageInspection.IconValidation validateIcon(byte[] bytes) {
        if (bytes == null) {
            return PluginPackageInspection.IconValidation.invalid(ICON_INVALID, "icon file is missing");
        }
        if (bytes.length == 0) {
            return PluginPackageInspection.IconValidation.invalid(ICON_INVALID, "icon file is empty");
        }
        if (bytes.length > MAX_ICON_BYTES) {
            return PluginPackageInspection.IconValidation.invalid(ICON_INVALID,
                    "icon exceeds 32 KiB");
        }
        String type = detectIconType(bytes);
        if (type == null) {
            return PluginPackageInspection.IconValidation.invalid(ICON_INVALID,
                    "icon type is not SVG/PNG/JPEG/WebP");
        }
        if ("svg".equals(type)) {
            String svg = new String(bytes, StandardCharsets.UTF_8);
            if (SVG_SCRIPT.matcher(svg).find()) {
                return PluginPackageInspection.IconValidation.invalid(ICON_INVALID,
                        "svg must not contain script");
            }
            if (SVG_EVENT_HANDLER.matcher(svg).find()) {
                return PluginPackageInspection.IconValidation.invalid(ICON_INVALID,
                        "svg must not contain event handlers");
            }
            if (SVG_EXTERNAL_REF.matcher(svg).find()) {
                return PluginPackageInspection.IconValidation.invalid(ICON_INVALID,
                        "svg must not reference external resources");
            }
            return PluginPackageInspection.IconValidation.ok("svg", "image/svg+xml");
        }
        return PluginPackageInspection.IconValidation.ok(type, contentTypeFor(type));
    }

    /** 按魔数判定图标类型；扩展名不参与判定（防"改名骗过校验"）。 */
    public String detectIconType(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            return null;
        }
        if (isPng(bytes)) {
            return "png";
        }
        if (isJpeg(bytes)) {
            return "jpg";
        }
        if (isWebp(bytes)) {
            return "webp";
        }
        if (looksLikeSvg(bytes)) {
            return "svg";
        }
        return null;
    }

    public String contentTypeFor(String extension) {
        String normalized = extension == null ? "" : extension.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "svg" -> "image/svg+xml";
            case "png" -> "image/png";
            case "jpg" -> "image/jpeg";
            case "webp" -> "image/webp";
            default -> throw new IllegalArgumentException("unsupported icon extension: " + extension);
        };
    }

    /** README 快照：截断到上限，不改变换行与正文（安装文档与详情页只读展示）。 */
    public String snapshotReadme(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.length() <= MAX_README_CHARS ? raw : raw.substring(0, MAX_README_CHARS);
    }

    private boolean declaresBundle(JsonNode root) {
        JsonNode dsh = root.path("dsh");
        if (!dsh.isObject()) {
            return false;
        }
        JsonNode bundle = dsh.path("bundle");
        if (bundle.isMissingNode() || bundle.isNull()) {
            return false;
        }
        if (bundle.isTextual()) {
            return !bundle.asText().isBlank();
        }
        if (bundle.isBoolean()) {
            return bundle.asBoolean();
        }
        return bundle.isObject() || bundle.isArray();
    }

    private String textOrNull(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() ? value.asText() : null;
    }

    private boolean isPng(byte[] bytes) {
        return bytes.length >= 8
                && (bytes[0] & 0xff) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47
                && bytes[4] == 0x0d && bytes[5] == 0x0a && bytes[6] == 0x1a && bytes[7] == 0x0a;
    }

    private boolean isJpeg(byte[] bytes) {
        return bytes.length >= 3 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8
                && (bytes[2] & 0xff) == 0xff;
    }

    private boolean isWebp(byte[] bytes) {
        if (bytes.length < 12) {
            return false;
        }
        String riff = new String(bytes, 0, 4, StandardCharsets.US_ASCII);
        String webp = new String(bytes, 8, 4, StandardCharsets.US_ASCII);
        return "RIFF".equals(riff) && "WEBP".equals(webp);
    }

    private boolean looksLikeSvg(byte[] bytes) {
        String head = new String(bytes, 0, Math.min(bytes.length, 4096), StandardCharsets.UTF_8);
        String stripped = head.replace("\uFEFF", "").stripLeading();
        if (stripped.startsWith("<?xml")) {
            int rootStart = stripped.indexOf("<svg");
            return rootStart >= 0;
        }
        return stripped.regionMatches(true, 0, "<svg", 0, 4);
    }

    /** 图标声明的允许扩展名集合（与契约同源，供断言使用）。 */
    public Set<String> allowedIconExtensions() {
        return ICON_EXTENSIONS;
    }
}
