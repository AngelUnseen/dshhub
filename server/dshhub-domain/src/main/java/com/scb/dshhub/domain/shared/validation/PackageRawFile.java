package com.scb.dshhub.domain.shared.validation;

/**
 * 载体里的原始条目：<b>未归一化</b>的路径 + 字节。
 *
 * <p>读取器（zip 解包、git 树、npm tarball）只负责把它取出来，不构造 {@link PackageEntry}：
 * 转成包内文件是调用方的统一职责。规则只有一处，两条来源才不会给同一份内容判出不同的
 * 路径、不同的 MIME，进而不同的 sha512。
 *
 * @param path  载体里写的原始条目名，可能带反斜杠、{@code ./} 前缀或结尾斜杠
 * @param bytes 该条目的完整内容
 */
public record PackageRawFile(String path, byte[] bytes) {
}
