package com.iflytek.dshhub.domain.security;

public interface ScanTaskProducer {
    void publishScanTask(ScanTask task);
}
