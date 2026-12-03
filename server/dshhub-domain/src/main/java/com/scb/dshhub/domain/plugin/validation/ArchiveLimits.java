package com.scb.dshhub.domain.plugin.validation;

/** 读取暂存包前必须应用的资源上限（design §7.6.2）；超限直接拒绝，不截断。 */
public record ArchiveLimits(int maxEntries,
                            long maxUncompressedBytes,
                            long maxEntryBytes,
                            long maxTextBytes,
                            int maxRatio,
                            long bombEntryThresholdBytes) {
}
