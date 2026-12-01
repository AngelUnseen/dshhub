package com.iflytek.dshhub.dto;

/**
 * 详情页版本历史的一行（design §7.2.1：**只读历史**）。
 *
 * <p>键集合是契约：多一个字段就可能多出一个"可复制/可安装"的入口，
 * 而"复制哪个版本就装哪个版本"的验收口径会被当场破坏。
 * 因此这里刻意只有六个只读字段，<b>不含</b> {@code installPrompt}、
 * <b>不含</b>安装文档路径、<b>不含</b>裁决徽标、<b>不含</b> registry 域名或仓库主机。
 *
 * @param version 精确版本号
 * @param publishTimestamp 上架时间（Unix 秒）
 * @param enginesDsh 声明的 DSH 版本约束；未声明为 {@code null}
 * @param sourceType 只写 {@code npm} 或 {@code git}
 * @param yanked 是否已撤版
 * @param latest 是否为当前最新已上架版本
 */
public record PluginVersionSummaryResponse(String version,
                                           Long publishTimestamp,
                                           String enginesDsh,
                                           String sourceType,
                                           boolean yanked,
                                           boolean latest) {
}
