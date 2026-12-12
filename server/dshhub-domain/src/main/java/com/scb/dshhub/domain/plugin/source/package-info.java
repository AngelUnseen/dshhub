/**
 * 插件分发来源解析与 npm 出站契约。
 *
 * <p>Git 不属于本包：它只是「仓库是否可达 + 导出文件」两项基础设施能力，实现与值对象全部在
 * {@code infra/plugin/git}，对上层暴露的形状是 {@code GitRepositorySource}。
 */
package com.scb.dshhub.domain.plugin.source;
