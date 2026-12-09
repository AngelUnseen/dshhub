package com.scb.dshhub.domain.plugin.validation;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 读取暂存包前必须应用的资源上限（design §7.6.2）；超限直接拒绝，不截断。 */
@Component
public record ArchiveLimits(int maxEntries,
                            long maxUncompressedBytes,
                            long maxEntryBytes,
                            long maxTextBytes,
                            int maxRatio,
                            long bombEntryThresholdBytes) {

    /** Spring 装配入口：zip bomb 阈值与单文件上限同源（保留原工厂语义）。 */
    @Autowired
    public ArchiveLimits(
            @Value("${dshhub.plugin.file.max-entries:2000}") int maxEntries,
            @Value("${dshhub.plugin.file.max-uncompressed-bytes:209715200}") long maxUncompressedBytes,
            @Value("${dshhub.plugin.file.max-entry-bytes:8388608}") long maxEntryBytes,
            @Value("${dshhub.plugin.file.max-text-bytes:524288}") long maxTextBytes,
            @Value("${dshhub.plugin.file.max-ratio:10}") int maxRatio) {
        this(maxEntries, maxUncompressedBytes, maxEntryBytes, maxTextBytes, maxRatio, maxEntryBytes);
    }
}
