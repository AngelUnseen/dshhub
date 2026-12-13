package com.scb.dshhub.dto;

import java.time.Instant;
import java.util.List;

/**
 * 审核用包内文件清单的响应体（design §7.2 / §7.6.2）。
 *
 * <p>裸对象下发（不经 {@code ApiResponse} 信封）：前端 {@code review-files.tsx} 直接
 * {@code response.json()}；同时下发服务端<b>实际生效</b>的上限 {@link Limits}，
 * 前端据此决定"可预览 / 只能下载"，不得自己硬编码上限。
 *
 * @param sha512    暂存包整包 sha512（与 {@code plugin_version.sha512} 同源）
 * @param fingerprint 内容指纹（{@code sha256:} 前缀，按 {@code path:sha256} 排序派生）；
 *                    与技能侧同算法、同口径。界面头部展示它而不是 {@code sha512}：
 *                    服务端构建每次都会重写整包字节，{@code sha512} 恒变，内容指纹才回答
 *                    「内容有没有变」。历史版本（无逐文件行）为 {@code null}
 * @param indexedAt 清单生成时刻（缓存命中时为首次遍历时刻）
 * @param entryCount 文件条目数（目录不产生条目）
 * @param totalBytes 整包解压总量
 * @param limits    服务端实际生效的资源上限
 * @param entries   完整扁平清单；超任一上限时整次 400（原 422 桶已拆），绝不返回半份清单
 */
public record PluginStagedFileListingResponse(String sha512,
                                              String fingerprint,
                                              Instant indexedAt,
                                              int entryCount,
                                              long totalBytes,
                                              Limits limits,
                                              List<Entry> entries) {

    /** 无指纹的历史形态（整包回退路径）；保留是为了让既有调用方不必编造一个假指纹。 */
    public PluginStagedFileListingResponse(String sha512, Instant indexedAt, int entryCount,
                                           long totalBytes, Limits limits, List<Entry> entries) {
        this(sha512, null, indexedAt, entryCount, totalBytes, limits, entries);
    }

    /** §7.6.2 上限表的响应投影。 */
    public record Limits(int maxEntries,
                         long maxUncompressedBytes,
                         long maxEntryBytes,
                         long maxTextBytes,
                         int maxRatio) {
    }

    /** 单个文件条目；目录不产生条目（§16 S21）。 */
    public record Entry(String path, long size, boolean binary, boolean sensitive) {
    }
}
