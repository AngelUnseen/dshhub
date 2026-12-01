package com.iflytek.dshhub.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/**
 * {@code GET /api/v1/plugins/scan-reports/{id}} 的响应体（design §7.2，治理侧完整证据）。
 *
 * <p>这是 v2.20 ② 之后<b>唯一</b>能看到 {@code 文件:行号} 证据与摘要的 HTTP 面：
 * 用户侧全撤不等于不扫描——扫描结论仍作上架闸门，完整报告留给治理侧（审核页与提交者视图）。
 * 因此本 DTO 与 {@link PluginScanSummaryResponse} 是"同一次扫描、两个面"：
 * 匿名面只有一个 {@code scanStatus}，这一面把证据原样交出。
 *
 * <p>三条实现选择：
 * <ol>
 *   <li>JSON 列用 {@link JsonNode} 而不是 {@code String}：直接透出字符串会把 JSON 再编码一层，
 *       治理页要二次 {@code JSON.parse}，也容易在日志里出现双重转义的乱码；</li>
 *   <li>{@code verdict} 给稳定 code（{@code clear} / {@code review} / {@code red}），
 *       不给中文文案——四种裁决的中文表述在 i18n 里，接口回显文案会让"改文案 = 改协议"；</li>
 *   <li>{@code reportTruncated} 必须与非截断报告同时下发：截断而不标记，等于让审核人
 *       把半份证据当成全份（§9.6 的体积上限正是为此存在）。</li>
 * </ol>
 *
 * @param reportId 报告 id（治理页深链用）
 * @param submissionId 该次扫描归属的提交 id
 * @param versionId 关联版本 id；红线场景为 {@code null}（不产生版本）
 * @param attemptNo 第几次尝试（从 1 开始）
 * @param status {@code SUCCESS} / {@code FAILED}；只有 {@code SUCCESS} 才有 {@code verdict}
 * @param verdict 裁决 code；失败尝试为 {@code null}
 * @param capabilities 能力清单 JSON（scanner 协议原文）
 * @param redLineCodes 红线 code 清单 JSON
 * @param summary 摘要 JSON
 * @param report 完整报告 JSON；失败尝试可能为 {@code null}
 * @param reportTruncated 报告是否被截断
 * @param toolVersion 扫描器版本（只在治理侧展示）
 * @param schemaVersion 报告 schema 版本
 * @param fingerprint 内容指纹
 * @param tarballSha512 被扫描 tarball 的 sha512（与版本行同源）
 * @param durationMs 扫描耗时（毫秒）；可能为 {@code null}
 * @param errorMessage 失败原因（已脱敏）；成功为 {@code null}
 * @param createdAt 该次尝试的创建时间
 */
public record PluginScanReportResponse(Long reportId,
                                       Long submissionId,
                                       Long versionId,
                                       int attemptNo,
                                       String status,
                                       String verdict,
                                       JsonNode capabilities,
                                       JsonNode redLineCodes,
                                       JsonNode summary,
                                       JsonNode report,
                                       boolean reportTruncated,
                                       String toolVersion,
                                       int schemaVersion,
                                       String fingerprint,
                                       String tarballSha512,
                                       Integer durationMs,
                                       String errorMessage,
                                       Instant createdAt) {
}
