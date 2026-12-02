package com.iflytek.dshhub.task.plugin;

import com.iflytek.dshhub.domain.plugin.PluginScanDecision;
import com.iflytek.dshhub.domain.plugin.PluginScanSpec;
import com.iflytek.dshhub.domain.plugin.PluginTrustScanPort;
import com.iflytek.dshhub.domain.plugin.TrustCheckReport;
import com.iflytek.dshhub.service.plugin.PluginPackageMaterializer;
import com.iflytek.dshhub.service.plugin.PluginRescanService;
import java.nio.file.Path;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "dshhub.plugin.submission", name = "worker-enabled",
        havingValue = "true", matchIfMissing = true)
public class PluginScanDriftWorker {
    private static final Logger log = LoggerFactory.getLogger(PluginScanDriftWorker.class);

    private final PluginRescanService rescans;
    private final PluginPackageMaterializer materializer;
    private final PluginTrustScanPort scanner;
    private final PluginScanDecision decision;
    private final String expectedToolVersion;

    public PluginScanDriftWorker(PluginRescanService rescans, PluginPackageMaterializer materializer,
                                 PluginTrustScanPort scanner, PluginScanDecision decision,
                                 @Value("${dshhub.plugin.scan.rescan-target-tool-version:}") String expectedToolVersion) {
        this.rescans = rescans;
        this.materializer = materializer;
        this.scanner = scanner;
        this.decision = decision;
        this.expectedToolVersion = expectedToolVersion.trim();
    }

    @Scheduled(fixedDelayString = "${dshhub.plugin.scan.rescan-interval-ms:5000}",
            scheduler = com.iflytek.dshhub.config.PluginSubmissionSchedulingConfig.SCHEDULER_BEAN_NAME)
    public void runOnce() {
        rescans.queueUpgrade(expectedToolVersion);
        for (PluginRescanService.Job job : rescans.claim()) {
            TrustCheckReport result = scan(job);
            if (job.targetToolVersion() != null && !job.targetToolVersion().equals(result.toolVersion())) {
                result = TrustCheckReport.incomplete(result.schemaVersion(), result.toolVersion(),
                        List.of("Scanner version did not match the configured upgrade target"));
            }
            rescans.complete(job, result, decision.judge(result));
        }
    }

    private TrustCheckReport scan(PluginRescanService.Job job) {
        Path tarball = null;
        try {
            var artifact = rescans.artifact(job);
            var version = artifact.version();
            String packageName = artifact.submission().getPackageName();
            String spec = version.getGitCommit() == null
                    ? PluginScanSpec.npm(packageName, version.getVersion())
                    : PluginScanSpec.git(version.getGitUrl(), version.getGitCommit());
            tarball = materializer.materializeForRescan(artifact.submission(), version);
            return scanner.scan(tarball, packageName, version.getVersion(), spec);
        } catch (RuntimeException failure) {
            log.warn("Plugin rescan failed: jobId={}, errorType={}", job.id(), failure.getClass().getSimpleName());
            return TrustCheckReport.incomplete(2, "unknown", List.of("Plugin rescan failed"));
        } finally {
            if (tarball != null) {
                materializer.cleanup(tarball.getParent());
            }
        }
    }
}
