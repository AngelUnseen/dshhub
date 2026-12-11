package com.scb.dshhub.infra.scanner;

import com.scb.dshhub.domain.security.ScannerType;
import com.scb.dshhub.domain.security.SecurityFinding;
import com.scb.dshhub.domain.security.SecurityScanRequest;
import com.scb.dshhub.domain.security.SecurityScanResponse;
import com.scb.dshhub.domain.security.SecurityScanner;
import com.scb.dshhub.domain.security.SecurityVerdict;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.infra.http.HttpClientException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plugin scanner adapter. Parses the Trust Scan report into the shared scan contract so the
 * consumer, audit table and retry semantics stay identical to the skill side.
 *
 * <p>它同时是传输层的唯一直连消费者：{@link PluginScannerService} 是 HTTP，报告类型
 * {@link PluginScannerReport} 留在 infra。早先两者之间还夹着 {@code PluginTrustScanPort} 接口，
 * 只有一份实现、一个调用方，属于纯间接，已删除。
 *
 * <p>Judgement is computed here, not taken from the tool: red lines win, capabilities（或补丁覆盖）
 * 次之，其余为 SAFE。这与技能侧 {@code SkillScannerAdapter#mapVerdict} 同一职责——适配器负责
 * 把工具结论投影成本站裁决，编排层不解析报告。
 */
public class PluginScannerAdapter implements SecurityScanner {

    public static final String OPTION_PACKAGE_NAME = "packageName";
    public static final String OPTION_VERSION = "version";
    public static final String OPTION_SPEC = "spec";

    private static final Logger log = LoggerFactory.getLogger(PluginScannerAdapter.class);
    private static final String SCANNER_TYPE = ScannerType.PLUGIN_SCANNER.getValue();
    private static final String SEVERITY_RED_LINE = "HIGH";
    private static final String SEVERITY_CAPABILITY = "MEDIUM";

    private final PluginScannerService scanner;

    public PluginScannerAdapter(PluginScannerService scanner) {
        this.scanner = scanner;
    }

    @Override
    public SecurityScanResponse scan(SecurityScanRequest request) {
        String packageName = option(request, OPTION_PACKAGE_NAME);
        String version = option(request, OPTION_VERSION);
        String spec = option(request, OPTION_SPEC);
        if (request.packagePath() == null || request.packagePath().isBlank()) {
            throw new SecurityScanException("Plugin scan task is missing its package path");
        }
        PluginScannerReport report;
        try {
            report = scanner.scan(Path.of(request.packagePath()), packageName, version, spec);
        } catch (LocalizedDomainException error) {
            throw translate(error);
        } catch (RuntimeException error) {
            log.warn("Plugin scan call failed: versionId={}, errorType={}",
                    request.versionId(), error.getClass().getSimpleName());
            throw unavailable("plugin scanner call failed");
        }
        return toResponse(request, report);
    }

    @Override
    public boolean isHealthy() {
        return true;
    }

    @Override
    public String getScannerType() {
        return SCANNER_TYPE;
    }

    /**
     * A report that cannot be read fails the attempt (fail closed). Retryable because the previous
     * worker treated an unusable report the same way; a transient truncation is worth one retry.
     */
    SecurityScanResponse toResponse(SecurityScanRequest request, PluginScannerReport report) {
        if (report == null) {
            throw unavailable("plugin scanner returned no report");
        }
        if (!report.mandatoryFieldsPresent()) {
            log.warn("Plugin scanner report is incomplete: versionId={}, errors={}",
                    request.versionId(), report.errors());
            throw unavailable("plugin scanner report is incomplete");
        }
        if (!report.errors().isEmpty()) {
            log.warn("Plugin scanner reported errors: versionId={}, errorCount={}",
                    request.versionId(), report.errors().size());
            throw unavailable("plugin scanner reported errors");
        }

        List<String> redLines = report.redLineCodes();
        List<String> capabilities = report.capabilities();
        List<SecurityFinding> findings = new ArrayList<>();
        if (redLines != null) {
            for (String code : redLines) {
                findings.add(finding(code, SEVERITY_RED_LINE, "red-line", report));
            }
        }
        if (capabilities != null) {
            for (String code : capabilities) {
                findings.add(finding(code, SEVERITY_CAPABILITY, "capability", report));
            }
        }

        SecurityVerdict verdict;
        String maxSeverity;
        if (!findings.isEmpty() && redLines != null && !redLines.isEmpty()) {
            verdict = SecurityVerdict.BLOCKED;
            maxSeverity = SEVERITY_RED_LINE;
        } else if (!findings.isEmpty() || hasPatchOverride(report.summary())) {
            verdict = SecurityVerdict.SUSPICIOUS;
            maxSeverity = SEVERITY_CAPABILITY;
        } else {
            verdict = SecurityVerdict.SAFE;
            maxSeverity = null;
        }

        return new SecurityScanResponse(
                request.scanId(),
                verdict,
                findings.size(),
                maxSeverity,
                List.copyOf(findings),
                Math.max(0L, report.durationMs()) / 1000.0,
                report.fingerprint()
        );
    }

    private static SecurityFinding finding(String code, String severity, String category,
                                           PluginScannerReport report) {
        String ruleId = code == null || code.isBlank() ? "UNKNOWN" : code;
        return new SecurityFinding(ruleId, severity, category, ruleId,
                "Reported by " + (report.toolVersion() == null || report.toolVersion().isBlank()
                        ? "plugin scanner" : report.toolVersion()),
                null, null, null, null, "plugin-scanner",
                Map.of("fingerprint", report.fingerprint() == null ? "" : report.fingerprint()));
    }

    private static boolean hasPatchOverride(Map<String, Object> summary) {
        if (summary == null || summary.isEmpty()) {
            return false;
        }
        if (Boolean.TRUE.equals(summary.get("patchOverride"))) {
            return true;
        }
        Object patch = summary.get("patch");
        return patch instanceof Map<?, ?> patchMap
                && (Boolean.TRUE.equals(patchMap.get("override"))
                || Boolean.TRUE.equals(patchMap.get("disable")));
    }

    private static String option(SecurityScanRequest request, String key) {
        Map<String, String> options = request.scanOptions();
        return options == null ? null : options.get(key);
    }

    /** Retryable stays retryable: the consumer keeps the task pending until the recovery window. */
    private static SecurityScanException translate(LocalizedDomainException error) {
        Object flag = error.details() == null ? null : error.details().get("retryable");
        boolean retryable = flag instanceof Boolean value && value;
        return retryable
                ? new SecurityScanException("Plugin scanner unavailable",
                        new HttpClientException(503, null))
                : new SecurityScanException("Plugin scan rejected",
                        new HttpClientException(400, null));
    }

    private static SecurityScanException unavailable(String reason) {
        return new SecurityScanException(reason, new HttpClientException(503, null));
    }
}
