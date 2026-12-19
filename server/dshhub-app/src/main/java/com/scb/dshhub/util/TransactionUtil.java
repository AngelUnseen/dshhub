package com.scb.dshhub.util;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 事务钩子的通用封装。
 */
public final class TransactionUtil {

    private TransactionUtil() {
    }

    /**
     * 在当前事务提交后执行动作；没有事务（或同步器未激活）时立即执行。
     *
     * @param action 要执行的动作，{@code null} 时忽略
     */
    public static void afterCommit(Runnable action) {
        if (action == null) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }
}
