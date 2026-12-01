package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginIndexState;
import com.iflytek.dshhub.domain.plugin.PluginIndexStateRepository;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * {@code plugin_index_state} 的 Spring Data 句柄（单行表）。
 *
 * <p>单独一层是因为 {@link PluginIndexStateRepository#findById(short)} 用 {@code short} 而不是
 * {@code Short}，与 {@link JpaRepository#findById(Object)} 的泛型签名不兼容；用一个薄适配器
 * 避免让 Spring Data 在方法解析阶段遇到重载歧义。
 */
public interface PluginIndexStateSpringDataRepository
        extends JpaRepository<PluginIndexState, Short> {

    default Optional<PluginIndexState> findByKey(short id) {
        return findById(Short.valueOf(id));
    }

    /**
     * 悲观写锁读取单行状态：{@code SELECT ... FOR UPDATE}。
     *
     * <p>索引 worker 的"认领"必须在行锁内完成 {@code 读 dirty/lease → gen+1 → 写}，
     * 否则两个副本会同时认领同一代并各自写一份 {@code v{n}.json}。刻意不用 ShedLock：
     * 单行上的行锁已经足够，且少一个外部依赖面。
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from PluginIndexState s where s.id = :id")
    Optional<PluginIndexState> lockByKey(@Param("id") short id);
}
