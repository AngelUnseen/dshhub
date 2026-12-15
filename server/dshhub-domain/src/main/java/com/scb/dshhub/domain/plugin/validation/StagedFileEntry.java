package com.scb.dshhub.domain.plugin.validation;

/**
 * 暂存包清单中的一个文件条目；目录不产生条目（S21）。
 *
 * <p>{@code id}/{@code sha256}/{@code contentType} 是逐文件行的元数据（与技能侧
 * {@code SkillFileResponse} 同形）；历史版本从整包索引回退时没有行 id，{@code id} 为
 * {@code null}。
 */
public record StagedFileEntry(String path, long size, boolean binary, boolean sensitive,
                              Long id, String sha256, String contentType) {

    /** 兼容只带路径、大小与判定标记的构造（历史调用方与整包回退的缺省元数据）。 */
    public StagedFileEntry(String path, long size, boolean binary, boolean sensitive) {
        this(path, size, binary, sensitive, null, null, null);
    }
}
