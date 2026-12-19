package com.scb.dshhub.repository;

import com.scb.dshhub.domain.plugin.Plugin;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * 平台隐藏插件治理列表的查询入口：跨所有 owner，仅 SUPER_ADMIN 可调用（由应用层把关）。
 */
public interface HiddenPluginQueryRepository {

    Page<Plugin> search(String keyword, Long namespaceId, Pageable pageable);
}
