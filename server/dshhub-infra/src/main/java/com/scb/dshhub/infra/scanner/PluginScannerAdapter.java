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
 * {@link PluginScannerApiResponse} 留在 infra。早先两者之间还夹着 {@code PluginTrustScanPort} 接口，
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

    /** 终态原因里最多保留几条工具错误，以及整句/单条的长度上限（它会进审计并被界面展示）。 */
    private static final int MAX_REASON_ERRORS = 3;
    private static final int MAX_REASON_CHARS = PackageReasonRedactor.MAX_REASON_CHARS;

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
        PluginScannerApiResponse report;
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
     * A report that cannot be read fails the attempt (fail closed), but the two failure shapes have
     * different retry semantics:
     *
     * <ul>
     *   <li>the tool said something about <em>this artifact</em> ({@code packageErrorsReported}) —
     *       deterministic for frozen bytes, so it is terminal and the reason is kept verbatim;</li>
     *   <li>the report structure itself is unreadable — a scanner-side problem, so it stays
     *       retryable and is recovered by the pending-reclaim window.</li>
     * </ul>
     */
    SecurityScanResponse toResponse(SecurityScanRequest request, PluginScannerApiResponse report) {
        if (report == null) {
            throw unavailable("plugin scanner returned no report");
        }
        if (report.packageErrorsReported()) {
            log.warn("Plugin scanner rejected the package: versionId={}, errors={}",
                    request.versionId(), report.errors());
            throw SecurityScanException.terminal(packageFailureReason(report));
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
                findings.add(finding(code, SEVERITY_RED_LINE, "red-line", report, null));
            }
        }
        if (capabilities != null) {
            for (String code : capabilities) {
                List<PluginScannerApiResponse.PluginEvidence> evidence = evidenceFor(report, code);
                if (evidence.isEmpty()) {
                    findings.add(finding(code, SEVERITY_CAPABILITY, "capability", report, null));
                    continue;
                }
                for (PluginScannerApiResponse.PluginEvidence row : evidence) {
                    findings.add(finding(code, SEVERITY_CAPABILITY, "capability", report, row));
                }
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

        String scanId = report.scanId() == null || report.scanId().isBlank()
                ? request.scanId() : report.scanId();
        return new SecurityScanResponse(
                scanId,
                verdict,
                findings.size(),
                maxSeverity,
                List.copyOf(findings),
                Math.max(0L, report.durationMs()) / 1000.0,
                report.fingerprint()
        );
    }

    private static SecurityFinding finding(String code, String severity, String category,
                                           PluginScannerApiResponse report,
                                           PluginScannerApiResponse.PluginEvidence evidence) {
        String ruleId = code == null || code.isBlank() ? "UNKNOWN" : code;
        // 技能侧 finding 的位置与片段在页面上一并展示；插件侧取自 evidence[]，没有证据时保持为空。
        String filePath = evidence == null ? null : evidence.file();
        Integer lineNumber = evidence == null ? null : evidence.line();
        String codeSnippet = evidence == null ? null : evidence.snippet();
        return new SecurityFinding(ruleId, severity, category, ruleId,
                "Reported by " + (report.toolVersion() == null || report.toolVersion().isBlank()
                        ? "plugin scanner" : report.toolVersion()),
                filePath, lineNumber, codeSnippet, null, "plugin-scanner",
                Map.of("fingerprint", report.fingerprint() == null ? "" : report.fingerprint()));
    }

    private static List<PluginScannerApiResponse.PluginEvidence> evidenceFor(
            PluginScannerApiResponse report, String capability) {
        if (capability == null || report.evidence() == null || report.evidence().isEmpty()) {
            return List.of();
        }
        return report.evidence().stream()
                .filter(row -> capability.equals(row.capability()))
                .toList();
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

    /**
     * Scanner status → shared exception. Retryable stays retryable (the consumer keeps the task
     * pending until the recovery window); everything the scanner rejected about the artifact itself
     * is terminal and keeps the transport detail as the failure reason, so the author is not left
     * with "scan failed" and no clue.
     */
    private static SecurityScanException translate(LocalizedDomainException error) {
        Object flag = error.details() == null ? null : error.details().get("retryable");
        boolean retryable = flag instanceof Boolean value && value;
        if (retryable) {
            return new SecurityScanException("Plugin scanner unavailable",
                    new HttpClientException(503, null));
        }
        Object detail = error.details() == null ? null : error.details().get("reason");
        String reason = detail instanceof String text && !text.isBlank()
                ? text
                : "the scanner rejected this package";
        return SecurityScanException.terminal(
                "Plugin scan failed: " + reason + ". Fix the package and resubmit it.");
    }

    private static SecurityScanException unavailable(String reason) {
        return new SecurityScanException(reason, new HttpClientException(503, null));
    }

    /**
     * 终态失败的原因文本：把工具的错误条目压成一句能照着改的话。
     *
     * <p>要用它就必须先脱敏——错误文本里可能出现容器内的绝对路径。这里只保留「哪里坏了」的
     * 相对路径片段，路径前缀一律替换成 {@code <package>}，并限制长度：它会写进
     * {@code security_audit.failure_reason} 并展示给作者，不是内部日志。
     */
    static String packageFailureReason(PluginScannerApiResponse report) {
        StringBuilder reason = new StringBuilder("Plugin scan failed: ");
        int appended = 0;
        for (String error : report.errors()) {
            if (appended == MAX_REASON_ERRORS) {
                break;
            }
            String text = sanitizeReasonPart(error);
            if (text.isBlank()) {
                continue;
            }
            if (appended > 0) {
                reason.append("; ");
            }
            reason.append(text);
            appended++;
        }
        if (appended == 0) {
            reason.append("the scanner could not analyse this package");
        }
        reason.append(". Fix the package and resubmit it, or retry the scan if you believe it is a scanner fault.");
        return reason.length() > MAX_REASON_CHARS
                ? reason.substring(0, MAX_REASON_CHARS)
                : reason.toString();
    }

    /** 去掉容器内绝对路径与换行，避免把宿主机/容器目录带进审计与界面。 */
    private static String sanitizeReasonPart(String raw) {
        return PackageReasonRedactor.part(raw);
    }
}
