package com.scb.dshhub.infra.plugin.index;

/**
 * 版本化索引键已被<b>不同字节</b>占用（design §8.3「版本键不可变」）。
 *
 * <p>为什么必须显式失败而不是"沿用已有对象"：发布方法返回的 {@code PluginIndexFileRef}
 * 会被 {@code switchPointer} 原样写进指针的 {@code sha256} / {@code size}。
 * 一旦对象存储里的字节与本次构建的字节不同却仍返回 ref，指针就会<b>描述一份不存在的正文</b>——
 * 客户端按 sha256 校验或按新契约解析时整份拒绝（例如 {@code $.metadata.categories must be an object}），
 * 而服务端日志里只有一条 debug。宁可让这一代构建失败（指针不动、上一版继续服务），
 * 也不能发布一份"指针与正文不符"的索引。
 */
public class IndexGenerationConflictException extends RuntimeException {

    private final String key;
    private final String storedSha256;
    private final String incomingSha256;

    public IndexGenerationConflictException(String key, String storedSha256, String incomingSha256) {
        super("Versioned plugin index key " + key + " already holds different bytes (stored sha256="
                + storedSha256 + ", incoming sha256=" + incomingSha256 + ")");
        this.key = key;
        this.storedSha256 = storedSha256;
        this.incomingSha256 = incomingSha256;
    }

    public String key() {
        return key;
    }

    public String storedSha256() {
        return storedSha256;
    }

    public String incomingSha256() {
        return incomingSha256;
    }
}
