package com.scb.dshhub.domain.plugin.archive;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** 包内文件清单的查找工具（与 {@code infra} 的 {@code PackageArchive} 语义一致，但不依赖它）。 */
public final class PackageArchiveFiles {

    private PackageArchiveFiles() {
    }

    /** 逐字节精确匹配（大小写敏感，不做 case-folding）。 */
    public static Optional<PackageArchiveFile> find(List<PackageArchiveFile> files, String path) {
        return files.stream().filter(file -> file.path().equals(path)).findFirst();
    }

    /**
     * 在包根查找指定文件名：兼容「根目录直放」与「多一层顶层目录」两种打包习惯。
     *
     * <p>与重建链路的历史行为保持一致——旧实现用的 {@code PackageArchive.findRootFile} 就是这套
     * 两级匹配，换成端口后不能顺手收窄成「只认根目录」，否则存量制品的重发会开始报
     * {@code package.json} 缺失。
     */
    public static Optional<PackageArchiveFile> findRootFile(List<PackageArchiveFile> files, String fileName) {
        Optional<PackageArchiveFile> direct = find(files, fileName);
        if (direct.isPresent()) {
            return direct;
        }
        String suffix = "/" + fileName;
        return files.stream()
                .filter(file -> file.path().toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT)))
                .filter(file -> file.path().indexOf('/') == file.path().length() - suffix.length())
                .findFirst();
    }
}
