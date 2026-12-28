package com.scb.dshhub.dto.dshaudit;

/** 与列表同一组 WHERE 条件聚合出的统计卡数据（覆盖全部命中行）。 */
public record DshSessionListStatsResponse(
        long sessionCount,
        long userCount,
        long totalTokens
) {}
