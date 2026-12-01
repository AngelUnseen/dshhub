package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.plugin.PluginIndexState;
import com.iflytek.dshhub.domain.plugin.PluginIndexStateRepository;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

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
}
