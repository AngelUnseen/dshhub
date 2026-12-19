package com.scb.dshhub.domain.security;

import java.util.Collection;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * Resolves the scanner that serves a task's {@link ScannerType}. Skill versions and plugin
 * versions share the consumer; the adapter is chosen per task rather than per deployment.
 */
public final class SecurityScannerRegistry {

    private final Map<ScannerType, SecurityScanner> scanners;

    public SecurityScannerRegistry(Collection<SecurityScanner> scanners) {
        EnumMap<ScannerType, SecurityScanner> byType = new EnumMap<>(ScannerType.class);
        for (SecurityScanner scanner : scanners) {
            ScannerType type = ScannerType.fromValue(scanner.getScannerType());
            SecurityScanner previous = byType.put(type, scanner);
            if (previous != null) {
                throw new IllegalStateException("Duplicate security scanner for type " + type.getValue());
            }
        }
        this.scanners = Map.copyOf(byType);
    }

    public Optional<SecurityScanner> find(ScannerType scannerType) {
        return Optional.ofNullable(scanners.get(scannerType));
    }

    public boolean isEmpty() {
        return scanners.isEmpty();
    }
}
