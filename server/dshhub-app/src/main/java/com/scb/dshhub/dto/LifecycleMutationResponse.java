package com.scb.dshhub.dto;

/**
 * 生命周期 / 治理动作的统一变更结果，插件与技能共用同一形状。
 *
 * <p>字段刻意与资源种类无关：插件与技能的治理动作都只回答「动了哪个容器、动了哪个版本、
 * 做了什么、结果状态是什么」这四件事，分成两份一模一样的 record 只会让前端与契约多维护一套类型。
 *
 * @param resourceId 容器 ID（插件或技能）
 * @param versionId 版本 ID；容器级动作（隐藏 / 恢复 / 归档）为 {@code null}
 * @param action 动作码，例如 {@code HIDE} / {@code UNHIDE} / {@code YANK}
 * @param status 动作后的目标状态名
 */
public record LifecycleMutationResponse(
        Long resourceId,
        Long versionId,
        String action,
        String status
) {
}
