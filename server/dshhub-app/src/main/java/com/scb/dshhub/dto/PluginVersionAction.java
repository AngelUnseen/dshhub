package com.scb.dshhub.dto;

/** 版本撤下 / 恢复的方向；与技能侧只有单向 yank 不同，插件侧保留恢复作为补救路径。 */
public enum PluginVersionAction {
    YANK,
    UNYANK
}
