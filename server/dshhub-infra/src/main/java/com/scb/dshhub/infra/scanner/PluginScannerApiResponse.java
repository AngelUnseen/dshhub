package com.scb.dshhub.infra.scanner;

import com.scb.dshhub.domain.plugin.scan.PluginScanVerdict;
import java.util.List;
import java.util.Map;

/**
 * Parsed Trust Scan response, handed from {@link PluginScannerService} straight to
 * {@link PluginScannerAdapter}.
 *
 * <p>It used to live in the domain as {@code TrustCheckReport}, next to a {@code PluginTrustScanPort}
 * interface with exactly one implementation. Both were transport shapes nobody outside infra needed,
 * so they moved here and the port is gone: the adapter now talks to the HTTP service directly and
 * this record never crosses a module boundary.
 *
 * <p>{@code errors} is {@code report.errors} from design §9.4: non-empty means the scanner could not
 * finish. {@code packageErrorsReported} says whether those errors came from the tool about the
 * artifact (deterministic, fail the attempt) or were synthesised here because the report structure
 * itself was unreadable (scanner-side, retryable). {@code verdict} stays {@code null} by design —
 * the scanner's own conclusion is not our gate, the adapter recomputes it.
 *
 * @param mandatoryFieldsPresent whether the five hard fields of {@code plugins[0]}
 *                               ({@code name/version/spec/capabilities/redLines}) are all present;
 *                               a missing one is {@code ERROR}, never {@code clear}
 * @param packageErrorsReported  whether {@code errors} contains at least one error the tool itself
 *                               raised about this artifact
 */
public record PluginScannerApiResponse(PluginScanVerdict verdict,
                                       List<String> capabilities,
                                       List<String> redLineCodes,
                                       Map<String, Object> summary,
                                       String fingerprint,
                                       String toolVersion,
                                       int schemaVersion,
                                       long durationMs,
                                       List<String> errors,
                                       boolean mandatoryFieldsPresent,
                                       boolean packageErrorsReported,
                                       String evidenceJson) {

    public PluginScannerApiResponse(PluginScanVerdict verdict, List<String> capabilities, List<String> redLineCodes,
                                    Map<String, Object> summary, String fingerprint, String toolVersion,
                                    int schemaVersion, long durationMs, List<String> errors,
                                    boolean mandatoryFieldsPresent) {
        this(verdict, capabilities, redLineCodes, summary, fingerprint, toolVersion, schemaVersion,
                durationMs, errors, mandatoryFieldsPresent, false, null);
    }

    public PluginScannerApiResponse {
        capabilities = capabilities == null ? null : List.copyOf(capabilities);
        redLineCodes = redLineCodes == null ? null : List.copyOf(redLineCodes);
        summary = summary == null ? Map.of() : Map.copyOf(summary);
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    /** Convenience construction for the parser's happy path: structure and hard fields are present. */
    public static PluginScannerApiResponse ok(PluginScanVerdict verdict,
                                              List<String> capabilities,
                                              List<String> redLineCodes,
                                              Map<String, Object> summary,
                                              String fingerprint,
                                              String toolVersion,
                                              int schemaVersion,
                                              long durationMs) {
        return new PluginScannerApiResponse(verdict, capabilities, redLineCodes, summary, fingerprint,
                toolVersion, schemaVersion, durationMs, List.of(), true, false, null);
    }

    /**
     * Structure is incomplete: the report itself could not be read (schema, {@code errors} field,
     * empty {@code plugins}, missing hard fields). This is a scanner-side problem, so the attempt
     * stays retryable.
     */
    public static PluginScannerApiResponse incomplete(int schemaVersion,
                                                      String toolVersion,
                                                      List<String> errors) {
        return incomplete(schemaVersion, toolVersion, errors, false);
    }

    /**
     * Same as {@link #incomplete} but keeps whether the tool reported errors <em>about the package</em>.
     *
     * <p>{@code packageErrorsReported} {@code true} means the scanner ran and said "I cannot judge
     * this artifact", which is deterministic for frozen bytes: rescanning the same tarball cannot
     * change the answer, so the adapter fails the attempt instead of holding it for the recovery
     * window. Synthesised structural complaints keep it {@code false}.
     */
    public static PluginScannerApiResponse incomplete(int schemaVersion,
                                                      String toolVersion,
                                                      List<String> errors,
                                                      boolean packageErrorsReported) {
        return new PluginScannerApiResponse(null, null, null, Map.of(), null, toolVersion, schemaVersion, 0L,
                errors, false, packageErrorsReported, null);
    }

    /** Whether this report carries a verdict worth storing ({@code ERROR} has no such value). */
    public boolean hasStorableVerdict() {
        return verdict != null;
    }
}
