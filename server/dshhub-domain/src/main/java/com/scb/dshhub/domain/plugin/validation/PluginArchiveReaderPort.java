package com.scb.dshhub.domain.plugin.validation;

import java.nio.file.Path;

/** 暂存 tarball 读取端口：只返回清单/单文件内容，不解压到公开路径（S21）。 */
public interface PluginArchiveReaderPort {

    StagedFileListing readIndex(Path tarball, ArchiveLimits limits);

    StagedEntryBytes readEntry(Path tarball, StagedFileEntry entry, ArchiveLimits limits);

    BinaryVerdict detectBinary(byte[] head, String path);
}
