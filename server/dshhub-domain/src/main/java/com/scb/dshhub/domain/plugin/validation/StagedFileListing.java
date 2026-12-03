package com.scb.dshhub.domain.plugin.validation;

import java.time.Instant;
import java.util.List;

/** 一次请求返回完整扁平清单，不提供逐目录接口（design §16 S21）。 */
public record StagedFileListing(Long submissionId,
                                String sha512,
                                Instant indexedAt,
                                int entryCount,
                                long totalBytes,
                                ArchiveLimits limits,
                                List<StagedFileEntry> entries) {
}
