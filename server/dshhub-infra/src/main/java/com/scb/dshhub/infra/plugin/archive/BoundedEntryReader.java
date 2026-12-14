package com.scb.dshhub.infra.plugin.archive;

import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

/**
 * 读一个条目时唯一的资源判定：单文件上限、整包未压缩上限、压缩比。
 *
 * <p>zip 与 tar.gz 两条载体共用这一份：上传入口现在按 magic bytes 认载体，
 * 若两个读取器各写一份上限判定，同一个包换个后缀就会得到不同的上限口径，
 * 甚至一边拒一边放。<b>数字与拒绝形态在这里只有一处。</b>
 *
 * <p>边读边判，命中任一条整包拒绝（不跳过、不截断）：等条目进了堆再判就已经晚了，
 * 而"跳过继续"会把超限条目变成静默丢失。
 */
final class BoundedEntryReader {

    private BoundedEntryReader() {
    }

    /**
     * 把当前条目的字节读完并返回。
     *
     * <p>调用方传进来的流必须<b>只覆盖当前条目</b>（{@code ZipArchiveInputStream} /
     * {@code TarArchiveInputStream} 在条目末尾返回 -1），这样三个上限都能按条目真实长度判，
     * 而不是按 central directory 里可能撒谎的声明值判。
     *
     * @param totalSoFar      本包在之前条目上已累计的未压缩字节
     * @param compressedBytes 整个上传载体的压缩字节数，用于压缩比；不确定时传 0 关闭该判定
     */
    static byte[] read(InputStream entryStream, ArchiveLimits limits, long totalSoFar,
                       long compressedBytes) throws IOException {
        long declared = 0L;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        while ((read = entryStream.read(chunk)) != -1) {
            declared += read;
            if (declared > limits.maxEntryBytes()) {
                throw tooLarge(declared, limits.maxEntryBytes());
            }
            if (totalSoFar + declared > limits.maxUncompressedBytes()) {
                throw limitExceeded("maxUncompressedBytes", limits.maxUncompressedBytes(),
                        totalSoFar + declared);
            }
            buffer.write(chunk, 0, read);
        }
        if (compressedBytes > 0 && limits.maxRatio() > 0) {
            long expanded = totalSoFar + declared;
            if (expanded / Math.max(compressedBytes, 1) > limits.maxRatio()) {
                throw limitExceeded("maxRatio", limits.maxRatio(),
                        expanded / Math.max(compressedBytes, 1));
            }
        }
        // 空文件是合法内容（占位文件、空的 .npmignore 都真实存在），不再整包拒绝。
        return buffer.toByteArray();
    }

    /**
     * 条目数上限：条目数在读之前就能算，不必等它进堆。
     *
     * <p>与三个字节上限共用同一个错误码与 {@code details.limit} 口径，
     * 否则「哪条上限被撞了」在 zip 与 tar.gz 上会是两种形状。
     */
    static LocalizedDomainException entryCountExceeded(long limitValue, int actualValue) {
        return limitExceeded("maxEntries", limitValue, actualValue);
    }

    private static LocalizedDomainException tooLarge(long actual, long limit) {
        return new DomainPayloadTooLargeException("plugin.error.archiveTooLarge",
                "PLUGIN_ARCHIVE_TOO_LARGE", Map.of("actualBytes", actual, "limitBytes", limit));
    }

    private static LocalizedDomainException limitExceeded(String limitName, long limitValue,
                                                         long actualValue) {
        return new DomainBadRequestException("plugin.error.stagedArchiveLimitExceeded",
                "PLUGIN_ARCHIVE_LIMIT_EXCEEDED",
                Map.of("limit", limitName, "limitValue", limitValue, "actualValue", actualValue));
    }
}
