package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensation;
import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensationRepository;
import com.scb.dshhub.domain.plugin.PluginStorageDeletionCompensationStatus;
import com.scb.dshhub.storage.ObjectStorageService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PluginStorageDeletionCompensationServiceTest {

    @Mock
    private PluginStorageDeletionCompensationRepository repository;
    @Mock
    private ObjectStorageService objectStorageService;

    private PluginStorageDeletionCompensationService service;

    @BeforeEach
    void setUp() {
        service = new PluginStorageDeletionCompensationService(repository, objectStorageService, new ObjectMapper());
    }

    @Test
    void recordFailure_persistsPendingKeysAndError() {
        service.recordFailure(11L, "global", "demo-plugin",
                List.of("plugin/11/101/package.tgz"), "boom");

        ArgumentCaptor<PluginStorageDeletionCompensation> captor =
                ArgumentCaptor.forClass(PluginStorageDeletionCompensation.class);
        verify(repository).save(captor.capture());
        PluginStorageDeletionCompensation saved = captor.getValue();
        assertThat(saved.getPluginId()).isEqualTo(11L);
        assertThat(saved.getNamespace()).isEqualTo("global");
        assertThat(saved.getSlug()).isEqualTo("demo-plugin");
        assertThat(saved.getStorageKeysJson()).contains("package.tgz");
        assertThat(saved.getLastError()).isEqualTo("boom");
        assertThat(saved.getStatus()).isEqualTo(PluginStorageDeletionCompensationStatus.PENDING);
        assertThat(saved.getAttemptCount()).isZero();
    }

    @Test
    void retryPendingCleanup_marksCompletedAfterSuccessfulDelete() {
        PluginStorageDeletionCompensation record = new PluginStorageDeletionCompensation(
                11L, "global", "demo-plugin", "[\"plugin/11/101/package.tgz\"]", "boom");
        given(repository.findTop100ByStatusOrderByCreatedAtAsc(PluginStorageDeletionCompensationStatus.PENDING))
                .willReturn(List.of(record));

        int retried = service.retryPendingCleanup();

        assertThat(retried).isEqualTo(1);
        verify(objectStorageService).deleteObjects(List.of("plugin/11/101/package.tgz"));
        assertThat(record.getStatus()).isEqualTo(PluginStorageDeletionCompensationStatus.COMPLETED);
    }

    @Test
    void retryPendingCleanup_keepsPendingAndTracksAttemptWhenDeleteFails() {
        PluginStorageDeletionCompensation record = new PluginStorageDeletionCompensation(
                11L, "global", "demo-plugin", "[\"plugin/11/101/package.tgz\"]", "boom");
        given(repository.findTop100ByStatusOrderByCreatedAtAsc(PluginStorageDeletionCompensationStatus.PENDING))
                .willReturn(List.of(record));
        doThrow(new RuntimeException("s3 down")).when(objectStorageService).deleteObjects(anyList());

        int retried = service.retryPendingCleanup();

        assertThat(retried).isEqualTo(1);
        assertThat(record.getStatus()).isEqualTo(PluginStorageDeletionCompensationStatus.PENDING);
        assertThat(record.getAttemptCount()).isEqualTo(1);
        assertThat(record.getLastError()).contains("s3 down");
    }
}
