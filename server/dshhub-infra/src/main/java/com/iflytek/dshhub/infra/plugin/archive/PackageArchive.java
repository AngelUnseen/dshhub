package com.iflytek.dshhub.infra.plugin.archive;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 解包后的包内容（内存内，已通过路径与大小校验）。
 *
 * <p>只用于两条受控路径：zip 上传规范化、暂存 tarball 的包内元数据读取。
 * 条目路径统一为 POSIX 相对路径（无前导 `/`、无 `..` 段），因此可以直接做精确查找。
 */
public record PackageArchive(List<File> files) {

    public PackageArchive {
        files = files == null ? List.of() : List.copyOf(files);
    }

    public record File(String path, byte[] bytes) {

        public File {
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

    public int fileCount() {
        return files.size();
    }

    public long totalBytes() {
        long total = 0L;
        for (File file : files) {
            total += file.size();
        }
        return total;
    }

    /** 逐字节精确匹配（大小写敏感，不做 case-folding）。 */
    public Optional<File> find(String path) {
        return files.stream().filter(file -> file.path().equals(path)).findFirst();
    }

    /**
     * 在包根查找指定文件名：兼容"根目录直放"与"多一层顶层目录"两种打包习惯
     * （npm tarball 的 {@code package/} 前缀在读取时已被剥离）。
     */
    public Optional<File> findRootFile(String fileName) {
        Optional<File> direct = find(fileName);
        if (direct.isPresent()) {
            return direct;
        }
        String suffix = "/" + fileName;
        return files.stream()
                .filter(file -> file.path().toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT)))
                .filter(file -> file.path().indexOf('/') == file.path().length() - suffix.length())
                .findFirst();
    }

    /** README 快照：取根目录 README（大小写不敏感），优先 `.md`。 */
    public Optional<File> findReadme() {
        List<String> candidates = List.of("README.md", "readme.md", "README.MD", "README.markdown",
                "README", "readme", "README.txt", "readme.txt");
        for (String candidate : candidates) {
            Optional<File> found = findRootFile(candidate);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }
}
