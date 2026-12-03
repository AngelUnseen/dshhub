package com.scb.dshhub.domain.plugin.validation;

/** 暂存包清单中的一个文件条目；目录不产生条目（S21）。 */
public record StagedFileEntry(String path, long size, boolean binary, boolean sensitive) {
}
