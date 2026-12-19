package com.scb.dshhub.infra.scanner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import com.scb.dshhub.domain.shared.exception.DomainBadGatewayException;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.infra.http.HttpClient;
import com.scb.dshhub.infra.http.HttpClientException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

/**
 * 插件扫描 HTTP 传输层（design §9.1 契约、§9.5 解析顺序、§9.6 脱敏）。
 *
 * <p>与技能侧 {@link SkillScannerService} 同层同职：只管「把 tarball 送过去、把响应读成对象」，
 * 不含本站裁决。早先这一层是 {@code PluginTrustScanPort} 接口 + 一个端口实现：端口只有适配器
 * 一个消费者、接口也只有一份实现，等于凭空多一层间接。现在适配器直连本类，报告类型
 * {@link PluginScannerApiResponse} 也留在 infra，不再有需要跨模块共享的传输模型。
 *
 * <p>三个容易做错的地方，这里都按契约实现：
 * <ol>
 *   <li><b>错误分类决定重试</b>：{@code 503 busy} / {@code 504 scan_timeout} / {@code 500 crash} 与
 *       网络错误可重试；{@code 400 unpack_failed} / {@code 422 invalid_package} / {@code 413 too_large}
 *       不可重试。把它们混成一个"扫描失败"会让坏包无限占 worker 或让抖动直接终结提交。
 *       分类结果落在<b>共享</b>领域异常上：可重试 → {@link DomainUnavailableException}，
 *       包体读不了 → {@link DomainBadRequestException}，超限 → {@link DomainPayloadTooLargeException}，
 *       报告不可用 → {@link DomainBadGatewayException}；可重试标记写 {@code details.retryable}，
 *       不再有插件专属的适配器异常类。</li>
 *   <li><b>解析顺序固定</b>：schema 版本 → {@code errors} → {@code plugins} 非空 → 五字段齐全 → 展示字段。
 *       任一步失败即 {@code ERROR}，绝不 fail open。</li>
 *   <li><b>不透传宿主机路径与凭据</b>：只保留 {@code dir} 之外的相对目录名；日志里只记状态码与错误类。</li>
 * </ol>
 */
public class PluginScannerService {

    private static final Logger log = LoggerFactory.getLogger(PluginScannerService.class);

    /** 可读 {@code schemaVersion} 集合；变更必须与解析器同一个 PR（design §9.5）。 */
    public static final List<Integer> SUPPORTED_SCHEMA_VERSIONS = List.of(2);

    /** 解析失败/结构不可用时的稳定错误码（design §7.4.1 异步 3 条之一）。 */
    public static final String INVALID_REPORT_CODE = "PLUGIN_SCAN_INVALID_REPORT";

    /** fail-closed 的"扫描未完成"稳定错误码（重试耗尽后落此码）。 */
    public static final String SCAN_FAILED_CODE = "PLUGIN_SCAN_FAILED";

    private static final int MAX_SUMMARY_CHARS = 2000;

    private final HttpClient httpClient;
    private final String baseUrl;
    private final String scanPath;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public PluginScannerService(
            HttpClient httpClient,
            String baseUrl,
            String scanPath) {
        this.httpClient = httpClient;
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.scanPath = scanPath == null || scanPath.isBlank() ? "/scan-plugin-upload" : scanPath;
    }

    public PluginScannerApiResponse scan(Path tarball, String packageName, String version, String spec) {
        if (tarball == null) {
            throw new IllegalArgumentException("tarball must not be null");
        }
        MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
        parts.add("package", new FileSystemResource(tarball));
        // 空值绝不进 multipart：WebClient 会以 `'part' must not be null` 在发请求前失败，
        // 那条异常还会被归类成"扫描器不可达"，把客户端缺参伪装成上游故障。
        addPart(parts, "name", packageName);
        addPart(parts, "version", version);
        addPart(parts, "spec", spec);
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.ACCEPT, "application/json");

        JsonNode payload;
        try {
            payload = httpClient.postMultipart(baseUrl + scanPath, parts, headers, JsonNode.class);
        } catch (HttpClientException e) {
            throw translate(e);
        } catch (RuntimeException e) {
            log.warn("Plugin scanner call failed: errorType={}", e.getClass().getSimpleName());
            throw scannerUnavailable("plugin scanner call failed");
        }
        return parse(payload);
    }

    private static void addPart(MultiValueMap<String, Object> parts, String name, String value) {
        if (value == null || value.isBlank()) {
            log.warn("Plugin scan request is missing the '{}' part", name);
            return;
        }
        parts.add(name, value);
    }

    /**
     * design §9.5 的六步解析。返回值里的 {@code verdict} 刻意留空：裁决由
     * {@link PluginScannerAdapter} 依据 {@code redLines} + {@code capabilities} 自行判定，
     * 不把工具自身的结论当作本站的闸门（两者等价，但本站要能独立复算）。
     */
    PluginScannerApiResponse parse(JsonNode payload) {
        if (payload == null || payload.isNull() || !payload.isObject()) {
            throw invalidReport("scan report is not a JSON object");
        }
        String toolVersion = textOrEmpty(payload, "toolVersion");
        int schemaVersion = payload.path("schemaVersion").isInt() ? payload.path("schemaVersion").asInt() : -1;
        if (!SUPPORTED_SCHEMA_VERSIONS.contains(schemaVersion)) {
            log.warn("Plugin scanner returned unsupported schemaVersion: {}", schemaVersion);
            throw invalidReport("unsupported scan report schema version");
        }
        JsonNode errors = payload.path("errors");
        if (!errors.isArray()) {
            return PluginScannerApiResponse.incomplete(schemaVersion, toolVersion, List.of("errors field missing"));
        }
        List<String> errorTexts = new ArrayList<>();
        for (JsonNode error : errors) {
            // 工具的错误条目是对象（{@code name/spec/message}），只留 message：name 是容器内临时目录，
            // 既没有诊断价值，也不该进审计和界面。
            errorTexts.add(truncate(errorMessageOf(error)));
        }
        boolean packageErrorsReported = !errorTexts.isEmpty();
        JsonNode plugins = payload.path("plugins");
        if (!plugins.isArray() || plugins.isEmpty()) {
            return PluginScannerApiResponse.incomplete(schemaVersion, toolVersion,
                    errorTexts.isEmpty() ? List.of("plugins field is empty") : errorTexts,
                    packageErrorsReported);
        }
        JsonNode first = plugins.get(0);
        boolean mandatoryFieldsPresent = first.isObject()
                && first.path("name").isTextual()
                && first.path("version").isTextual()
                && first.path("spec").isTextual()
                && first.path("capabilities").isArray()
                && first.path("redLines").isArray();
        if (!mandatoryFieldsPresent) {
            return PluginScannerApiResponse.incomplete(schemaVersion, toolVersion,
                    append(errorTexts, "mandatory plugin fields are missing"), packageErrorsReported);
        }

        List<String> capabilities = stringList(first.path("capabilities"));
        List<String> redLines = stringList(first.path("redLines"));
        Map<String, Object> summary = new LinkedHashMap<>();
        String summaryText = textOrEmpty(first, "summary");
        if (!summaryText.isBlank()) {
            summary.put("summary", truncate(summaryText));
        }
        if (first.path("patchOverride").isBoolean() && first.path("patchOverride").asBoolean()) {
            summary.put("patchOverride", Boolean.TRUE);
        }
        JsonNode patch = first.path("patch");
        if (patch.isObject()) {
            if (patch.path("override").asBoolean(false)) {
                summary.put("patchOverride", Boolean.TRUE);
            }
            Map<String, Object> patchSummary = new LinkedHashMap<>();
            if (patch.path("override").isBoolean()) {
                patchSummary.put("override", patch.path("override").asBoolean());
            }
            if (patch.path("disable").isBoolean()) {
                patchSummary.put("disable", patch.path("disable").asBoolean());
            }
            if (!patchSummary.isEmpty()) {
                summary.put("patch", patchSummary);
            }
        }
        String fingerprint = textOrEmpty(first, "fingerprint");
        String resolvedFingerprint = fingerprint.isBlank()
                ? derivedFingerprint(packageNameOf(first), versionOf(first), toolVersion, redLines, capabilities)
                : fingerprint;
        long durationMs = payload.path("durationMs").isNumber() ? payload.path("durationMs").asLong() : 0L;
        // The scanner sanitizes evidence snippets and destinations before returning them.
        List<PluginScannerApiResponse.PluginEvidence> evidence = evidenceOf(first.path("evidence"));
        // scan_id 由扫描器侧生成并随报告返回（与技能扫描器一致），不在这里本地伪造。
        String scanId = blankToNull(textOrEmpty(payload, "scanId"));
        if (scanId == null) {
            scanId = blankToNull(textOrEmpty(payload, "scan_id"));
        }
        return new PluginScannerApiResponse(null, capabilities, redLines, summary, resolvedFingerprint,
                toolVersion, schemaVersion, durationMs, errorTexts, true, packageErrorsReported,
                evidence, scanId);
    }

    /**
     * {@code evidence[]} → 位置与片段。每条证据按 {@code capability} 归属，只读展示字段：
     * {@code capability/file/line/snippet/rule}，缺失或类型不对的项直接跳过，不让坏字段拖垮整份报告。
     */
    private static List<PluginScannerApiResponse.PluginEvidence> evidenceOf(JsonNode array) {
        if (!array.isArray()) {
            return List.of();
        }
        List<PluginScannerApiResponse.PluginEvidence> rows = new ArrayList<>();
        for (JsonNode node : array) {
            if (!node.isObject()) {
                continue;
            }
            String capability = blankToNull(textOrEmpty(node, "capability"));
            String file = blankToNull(textOrEmpty(node, "file"));
            String snippet = blankToNull(textOrEmpty(node, "snippet"));
            String rule = blankToNull(textOrEmpty(node, "rule"));
            Integer line = node.path("line").isInt() ? node.path("line").asInt() : null;
            if (capability == null && file == null && snippet == null) {
                continue;
            }
            rows.add(new PluginScannerApiResponse.PluginEvidence(capability, file, line, snippet, rule));
        }
        return List.copyOf(rows);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 一条错误条目的可读文本：对象取 {@code message}，文本原样，其余退回 JSON。
     *
     * <p>{@code name} 字段是扫描器容器内的临时目录（{@code /tmp/dshhub-plugin-scans/...}），
     * 那条路径会一路进审计与界面，所以只保留作者能据此修包的那句话。
     */
    private static String errorMessageOf(JsonNode error) {
        if (error.isTextual()) {
            return error.asText();
        }
        JsonNode message = error.path("message");
        if (message.isTextual() && !message.asText().isBlank()) {
            return message.asText();
        }
        return error.toString();
    }

    /**
     * 扫描器 HTTP 状态 → 共享异常类型。可重试与否写进 {@code details.retryable}，
     * 由 worker 读 {@code details}（而不是 instanceof 猜），分类口径与 design §9.1 一致。
     */
    private LocalizedDomainException translate(HttpClientException e) {
        int status = e.getStatusCode();
        log.warn("Plugin scanner responded with status={}", status);
        return switch (status) {
            case 400 -> new DomainBadRequestException("plugin.error.scanPackageInvalid",
                    "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID",
                    scanDetails(false, "plugin scanner could not unpack the package"));
            case 413 -> new DomainPayloadTooLargeException("plugin.error.archiveTooLarge",
                    "PLUGIN_ARCHIVE_TOO_LARGE",
                    scanDetails(false, "package exceeds the scanner unpack limits"));
            case 422 -> new DomainBadRequestException("plugin.error.scanPackageInvalid",
                    "PLUGIN_VALIDATION_PACKAGE_JSON_INVALID",
                    scanDetails(false, "package metadata does not match the submission"));
            case 503 -> scannerUnavailable("plugin scanner is busy");
            case 504 -> scannerUnavailable("plugin scanner exceeded its scan budget");
            case 500 -> scannerUnavailable("plugin scanner crashed");
            case 0 -> scannerUnavailable("plugin scanner is unreachable");
            default -> status >= 500
                    ? scannerUnavailable("plugin scanner failed")
                    : invalidReport("plugin scanner rejected the request");
        };
    }

    /** 依赖不可用 + 可稍后重试：503 + {@code PLUGIN_SCAN_FAILED}。 */
    private static LocalizedDomainException scannerUnavailable(String reason) {
        return new DomainUnavailableException("plugin.error.scanFailed", SCAN_FAILED_CODE,
                scanDetails(true, reason));
    }

    /** 扫描报告不可用（上游回了我们无法信任的内容）：502，重发也不会变好。 */
    private static LocalizedDomainException invalidReport(String reason) {
        return new DomainBadGatewayException("plugin.error.scanInvalidReport",
                INVALID_REPORT_CODE, scanDetails(false, reason));
    }

    private static Map<String, Object> scanDetails(boolean retryable, String reason) {
        return Map.of("retryable", retryable, "reason", reason);
    }

    /**
     * 内容指纹：工具未提供时按"包坐标 + 工具版本 + 红线 + 能力"派生。
     * 留空会让放行无法绑定（放行键是 {@code package@version + fingerprint}），因此必须补全。
     */
    static String derivedFingerprint(String packageName, String version, String toolVersion,
                                     List<String> redLines, List<String> capabilities) {
        String material = String.join("|",
                packageName == null ? "" : packageName,
                version == null ? "" : version,
                toolVersion == null ? "" : toolVersion,
                String.join(",", sorted(redLines)),
                String.join(",", sorted(capabilities)));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(material.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(String.format("%02x", value & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required for scan fingerprints", e);
        }
    }

    private static List<String> sorted(List<String> values) {
        if (values == null) {
            return List.of();
        }
        return values.stream().filter(v -> v != null && !v.isBlank()).sorted().toList();
    }

    private static List<String> append(List<String> values, String extra) {
        List<String> result = new ArrayList<>(values == null ? List.of() : values);
        result.add(extra);
        return result;
    }

    private static List<String> stringList(JsonNode array) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : array) {
            if (node.isTextual()) {
                values.add(truncate(node.asText()));
            } else if (node.isObject()) {
                String code = textOrEmpty(node, "code");
                values.add(code.isBlank() ? truncate(node.toString()) : code);
            }
        }
        return values;
    }

    private static String packageNameOf(JsonNode plugin) {
        return textOrEmpty(plugin, "name");
    }

    private static String versionOf(JsonNode plugin) {
        return textOrEmpty(plugin, "version");
    }

    private static String textOrEmpty(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() ? value.asText() : "";
    }

    private static String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= MAX_SUMMARY_CHARS ? value : value.substring(0, MAX_SUMMARY_CHARS);
    }

    private static String normalizeBaseUrl(String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            throw new IllegalArgumentException("scanner base url must not be blank");
        }
        URI uri = URI.create(rawBaseUrl);
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("Scanner base URL must use http or https");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("Scanner base URL must include a host");
        }
        String normalized = uri.toString();
        return normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }

    /** 供裁决侧判断"报告是否可落库"时复用同一份可读集合。 */
    public static boolean isSupportedSchemaVersion(int schemaVersion) {
        return SUPPORTED_SCHEMA_VERSIONS.contains(schemaVersion);
    }

    /** 报告里可能出现的 verdict 文本 → 本站枚举；未知值返回 {@code null}（不猜）。 */
    public static PluginScanVerdict verdictFromTool(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.toLowerCase(java.util.Locale.ROOT)) {
            case "clear" -> PluginScanVerdict.CLEAR;
            case "review" -> PluginScanVerdict.REVIEW;
            case "red" -> PluginScanVerdict.RED;
            default -> null;
        };
    }
}
