package com.iflytek.dshhub.domain.plugin;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 异步提交状态机的持久化契约。 */
public interface PluginSubmissionRepository {

    Optional<PluginSubmission> findById(Long id);

    Optional<PluginSubmission> findActiveByPackageNameAndVersion(String packageName, String version);

    List<PluginSubmission> findDispatchable(Instant now, int limit);

    List<PluginSubmission> findBySubmitter(String submittedBy);

    PluginSubmission save(PluginSubmission submission);

    void flush();
}
