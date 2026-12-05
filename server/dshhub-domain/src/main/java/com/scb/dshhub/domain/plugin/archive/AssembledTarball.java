package com.scb.dshhub.domain.plugin.archive;

/**
 * 一次装配产出的制品字节及其可复核摘要。
 *
 * <p>{@code sha512} 是装配器对最终字节算出的摘要，而不是调用方事后补算：只有产出方
 * 才知道「这份字节就是即将分发的那份」，摘要必须与字节同源（design §16「被扫字节 = 被发字节」）。
 */
public record AssembledTarball(byte[] bytes, String sha512, int entryCount, long uncompressedBytes) {

    public AssembledTarball {
        if (bytes == null) {
            throw new IllegalArgumentException("bytes must not be null");
        }
        if (sha512 == null || !sha512.matches("[0-9a-f]{128}")) {
            throw new IllegalArgumentException("sha512 must be a 128-char lowercase hex digest");
        }
    }

    public int size() {
        return bytes.length;
    }
}
