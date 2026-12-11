/**
 * 插件安全扫描的领域契约：扫描轮次的生命周期回调（{@link com.scb.dshhub.domain.plugin.scan.PluginScanLifecyclePort}）
 * 与历史裁决取值（{@link com.scb.dshhub.domain.plugin.scan.PluginScanVerdict}）。
 *
 * <p>扫描器的 wire 契约与报告模型刻意不在这里：它们是 infra 的传输细节
 * （{@code com.scb.dshhub.infra.scanner.PluginScannerService} / {@code PluginScannerReport}），
 * 不再有跨模块共享的端口与 DTO。
 */
package com.scb.dshhub.domain.plugin.scan;
