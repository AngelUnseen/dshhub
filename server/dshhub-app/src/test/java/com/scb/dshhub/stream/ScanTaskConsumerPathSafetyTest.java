package com.scb.dshhub.stream;

import static org.assertj.core.api.Assertions.assertThat;

import com.scb.dshhub.domain.security.ScanTaskProducer;
import com.scb.dshhub.domain.security.SecurityScanService;
import com.scb.dshhub.domain.security.SecurityScanner;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.observability.MessageObservationSupport;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import io.micrometer.observation.ObservationRegistry;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;

class ScanTaskConsumerPathSafetyTest {

    @Test
    void cleanupTempPath_ignoresPathsOutsideScanTempDirectory() throws Exception {
        SecurityScanner scanner = org.mockito.Mockito.mock(SecurityScanner.class);
        org.mockito.Mockito.when(scanner.getScannerType()).thenReturn("skill-scanner");
        ScanTaskConsumer consumer = new ScanTaskConsumer(
                org.mockito.Mockito.mock(RedissonClient.class),
                "scan-stream",
                "scan-group",
                scanner,
                org.mockito.Mockito.mock(SecurityScanService.class),
                org.mockito.Mockito.mock(SkillVersionRepository.class),
                org.mockito.Mockito.mock(ScanTaskProducer.class),
                org.mockito.Mockito.mock(ObjectStorageService.class),
                new MessageObservationSupport(ObservationRegistry.NOOP, new RequestIdAccessor())
        );
        Path outsideFile = Files.createTempFile("scan-cleanup-", ".txt");
        Files.writeString(outsideFile, "keep");

        Method cleanup = ScanTaskConsumer.class.getDeclaredMethod("cleanupTempPath", String.class);
        cleanup.setAccessible(true);
        cleanup.invoke(consumer, outsideFile.toString());

        assertThat(Files.exists(outsideFile)).isTrue();
        Files.deleteIfExists(outsideFile);
    }
}
