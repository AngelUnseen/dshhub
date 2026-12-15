package com.scb.dshhub.domain.plugin.validation;

import java.time.Instant;
import java.util.List;

/**
 * 一次请求返回完整扁平清单，不提供逐目录接口（design §16 S21）。
 *
 * @param versionId   版本 id
 * @param sha512      版本记录在案的**包** sha512；构建后的版本这里指向产物，源码树受理的
 *                    版本在构建完成前为 {@code null}
 * @param fingerprint 内容指纹（{@code path:sha256} 排序派生）；文件浏览头部用它作为版本身份。
 *                    构建会重写整包字节，整包 sha512 每次都不一样，内容指纹才是「内容有没有变」
 *                    的答案。历史版本（无逐文件行）为 {@code null}
 * @param indexedAt   清单生成时刻
 * @param entryCount  文件条目数
 * @param totalBytes  解压总量
 * @param limits      实际生效的资源上限
 * @param entries     完整扁平清单
 */
public record StagedFileListing(Long versionId,
                                String sha512,
                                String fingerprint,
                                Instant indexedAt,
                                int entryCount,
                                long totalBytes,
                                PluginPublishProperties limits,
                                List<StagedFileEntry> entries) {

    /** 无指纹的历史形态；保留是为了让整包回退路径与既有调用方不必编造一个假指纹。 */
    public StagedFileListing(Long versionId, String sha512, Instant indexedAt, int entryCount,
                             long totalBytes, PluginPublishProperties limits, List<StagedFileEntry> entries) {
        this(versionId, sha512, null, indexedAt, entryCount, totalBytes, limits, entries);
    }
}
