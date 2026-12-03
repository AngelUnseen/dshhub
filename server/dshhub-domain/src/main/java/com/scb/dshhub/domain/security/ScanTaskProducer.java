package com.scb.dshhub.domain.security;

public interface ScanTaskProducer {
    void publishScanTask(ScanTask task);
}
