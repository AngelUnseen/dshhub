package com.scb.dshhub.domain.plugin.archive;

/**
 * 包内容中的单个文件：{@code path} 为包内相对 POSIX 路径（无前导 {@code /}、无 {@code ..} 段）。
 *
 * <p>这是<b>纯数据</b>，刻意不携带任何归档格式语义：tar.gz 的 {@code package/} 根前缀、mtime、
 * uid/gid、权限位都属于「用什么装」而不是「装了什么」，因此只在 infra 适配器里出现，
 * 不进入领域模型的词汇表。
 */
public record PackageArchiveFile(String path, byte[] bytes) {

    public PackageArchiveFile {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("path must not be blank");
        }
        if (bytes == null) {
            throw new IllegalArgumentException("bytes must not be null");
        }
    }

    public int size() {
        return bytes.length;
    }
}
