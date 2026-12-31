package com.scb.dshhub.repository;

import com.scb.dshhub.domain.dshaudit.DshSession;
import com.scb.dshhub.dto.dshaudit.DshSessionListStatsResponse;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** 会话审计列表的复杂筛选与统计聚合（与列表同一组 WHERE 条件）。 */
public interface DshSessionQueryRepository {

    List<DshSession> search(String q, List<String> userIds, String parseStatus,
                            Instant sessionStartFrom, Instant sessionStartTo, int page, int size);

    long count(String q, List<String> userIds, String parseStatus,
               Instant sessionStartFrom, Instant sessionStartTo);

    DshSessionListStatsResponse stats(String q, List<String> userIds, String parseStatus,
                                      Instant sessionStartFrom, Instant sessionStartTo);

    Map<String, String> userDisplayNames(Collection<String> userIds);

    /** 按 id 读取，供详情 / 投影 / reparse 使用；不在仓储层写审计。 */
    java.util.Optional<DshSession> findById(Long id);
}
