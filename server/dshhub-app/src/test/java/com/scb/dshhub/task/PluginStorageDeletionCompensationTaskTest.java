package com.scb.dshhub.task;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.service.plugin.PluginStorageDeletionCompensationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PluginStorageDeletionCompensationTaskTest {

    @Mock
    private PluginStorageDeletionCompensationService compensationService;

    private PluginStorageDeletionCompensationTask task;

    @BeforeEach
    void setUp() {
        task = new PluginStorageDeletionCompensationTask(compensationService);
    }

    @Test
    void retryPendingCleanup_delegatesToCompensationService() {
        when(compensationService.retryPendingCleanup()).thenReturn(2);

        task.retryPendingCleanup();

        verify(compensationService).retryPendingCleanup();
    }
}
