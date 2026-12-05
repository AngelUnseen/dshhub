package com.scb.dshhub.dto;

/**
 * 撤下 / 恢复版本请求。
 *
 * <p>{@code reason} 与技能侧 {@code AdminSkillActionRequest} 同形：自由文本、可选、不做校验。
 * {@code action} 是插件侧独有的方向位（技能侧只有单向 yank），不传等价于 {@code YANK}。
 */
public record PluginVersionYankRequest(String reason,
                                       PluginVersionAction action) {

    public boolean unyankRequested() {
        return action == PluginVersionAction.UNYANK;
    }
}
