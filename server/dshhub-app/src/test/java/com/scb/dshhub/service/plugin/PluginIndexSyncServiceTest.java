package com.scb.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PluginIndexSyncServiceTest {

    @Mock
    private PluginIndexService pluginIndexService;

    @Test
    @DisplayName("markDirty 委派给索引门面，只调一次")
    void markDirtyDelegatesToTheIndexService() {
        new PluginIndexSyncService(pluginIndexService).rebuildPlugin();

        verify(pluginIndexService, times(1)).markDirty();
    }

    @Test
    @DisplayName("标脏失败重试一次后吞掉异常：业务已提交，不能因索引状态行没更新而回滚")
    void markDirtySwallowsTheFailureAfterRetrying() {
        doThrow(new IllegalStateException("boom")).when(pluginIndexService).markDirty();

        assertThatCode(() -> new PluginIndexSyncService(pluginIndexService).rebuildPlugin())
                .doesNotThrowAnyException();
        verify(pluginIndexService, times(PluginIndexSyncService.MARK_DIRTY_MAX_ATTEMPTS)).markDirty();
    }
}
