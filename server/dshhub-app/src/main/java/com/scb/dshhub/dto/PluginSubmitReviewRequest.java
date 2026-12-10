package com.scb.dshhub.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * Request to submit a plugin version for review.
 *
 * <p>字段与校验逐字对齐技能侧 {@link SubmitReviewRequest}：提审同时声明目标可见范围，
 * 审核通过时写回容器；{@code PRIVATE} 不走审核，因此不在允许值里。
 */
public record PluginSubmitReviewRequest(
    @NotBlank(message = "Version is required")
    String version,

    @NotBlank(message = "Target visibility is required")
    @Pattern(regexp = "PUBLIC|NAMESPACE_ONLY", message = "Target visibility must be PUBLIC or NAMESPACE_ONLY")
    String targetVisibility
) {}
