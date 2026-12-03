package com.scb.dshhub.domain.plugin.scan;

/** 单次扫描尝试的状态；失败尝试绝不覆盖版本上的裁决。 */
public enum ScanReportStatus {
    SUCCESS,
    FAILED
}
