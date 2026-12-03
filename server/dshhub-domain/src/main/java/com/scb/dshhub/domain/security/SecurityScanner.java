package com.scb.dshhub.domain.security;

public interface SecurityScanner {
    SecurityScanResponse scan(SecurityScanRequest request);

    boolean isHealthy();

    String getScannerType();
}
