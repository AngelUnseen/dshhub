package com.scb.dshhub.domain.plugin.validation;

/** 暂存条目的二进制/敏感文件判定结果。 */
public record BinaryVerdict(boolean binary, boolean sensitive, String detectedType) {
}
