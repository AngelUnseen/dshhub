package com.scb.dshhub.repository;

import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.dto.PluginSummaryResponse;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/** Owner-facing plugin queries and page-bounded lifecycle projections. */
public interface MyPluginQueryRepository {

    /**
     * 按独立归属人取回候选插件（owner_id），供内存态关键词 / 命名空间 / 生命周期筛选。
     * hidden 与 REMOVED 的排除交给调用方的筛选判定，ARCHIVED 筛选仍需要看到 REMOVED 行。
     */
    List<Plugin> findOwnPlugins(String userId, String keyword, Long namespaceId);

    /** 待审核专用分页查询：LATERAL 解析版本态，count 与 rows 共用同一谓词。 */
    Page<Plugin> findPendingPlugins(String ownerId, String keyword, Long namespaceId, Pageable pageable);

    List<PluginSummaryResponse> getPluginSummaries(List<Plugin> plugins, String userId);

    /** 隐藏治理视图专用摘要：跨 owner、不补 awaitingPublication。 */
    List<PluginSummaryResponse> getHiddenPluginSummaries(List<Plugin> plugins);

    Map<Long, PluginVersion> getAwaitingPublication(List<Plugin> plugins);

    /**
     * 「我的插件」行内管理说明用：每个插件当前 {@code PENDING} 的可见范围申请
     * （目标范围 + 审核任务 id），与技能侧 {@code MySkillQueryRepository#getManagementStates} 同形。
     * 没有待审申请的插件不出现在返回的 Map 里。
     */
    Map<Long, PluginSummaryResponse.ManagementState> getPendingVisibilityRequests(List<Plugin> plugins);
}
