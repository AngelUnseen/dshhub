package com.scb.dshhub.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicBoolean;

import com.scb.dshhub.util.TransactionUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class TransactionHooksTest {

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("没有事务同步器时立即执行")
    void runsImmediatelyWithoutAnActiveTransaction() {
        AtomicBoolean executed = new AtomicBoolean();

        TransactionUtil.afterCommit(() -> executed.set(true));

        assertThat(executed).isTrue();
    }

    @Test
    @DisplayName("有事务同步器时推迟到提交之后执行")
    void defersUntilCommitWhenSynchronizationIsActive() {
        AtomicBoolean executed = new AtomicBoolean();
        TransactionSynchronizationManager.initSynchronization();

        TransactionUtil.afterCommit(() -> executed.set(true));
        assertThat(executed).as("注册阶段不允许执行").isFalse();

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(executed).isTrue();
    }

    @Test
    @DisplayName("null 动作被忽略")
    void ignoresNullActions() {
        TransactionUtil.afterCommit(null);

        assertThat(TransactionSynchronizationManager.isSynchronizationActive()).isFalse();
    }
}
