package com.scb.dshhub.domain.shared.validation;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 包内文件清单的查找工具。
 *
 * <p>技能包与插件包共用同一份实现：两侧的包容器都是 {@link PackageEntry} 的列表，按路径回查
 * （清单文件、补丁文件、图标、README）是唯一需要的随机访问能力，没有必要再包一层归档对象。
 */
public final class PackageEntries {

    private PackageEntries() {
    }

    /** 逐字节精确匹配（大小写敏感，不做 case-folding）。 */
    public static Optional<PackageEntry> find(List<PackageEntry> entries, String path) {
        return entries.stream().filter(entry -> entry.path().equals(path)).findFirst();
    }

    /**
     * 在包根查找指定文件名：兼容「根目录直放」与「多一层顶层目录」两种打包习惯
     * （npm tarball 的 {@code package/} 前缀在读取时已被剥离）。
     *
     * <p>两级匹配是历史行为，不能收窄成「只认根目录」，否则存量包会开始报清单文件缺失。
     */
    public static Optional<PackageEntry> findRootFile(List<PackageEntry> entries, String fileName) {
        Optional<PackageEntry> direct = find(entries, fileName);
        if (direct.isPresent()) {
            return direct;
        }
        String suffix = "/" + fileName;
        return entries.stream()
                .filter(entry -> entry.path().toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT)))
                .filter(entry -> entry.path().indexOf('/') == entry.path().length() - suffix.length())
                .findFirst();
    }

    /** README 快照：取根目录 README（大小写不敏感），优先 Markdown。 */
    public static Optional<PackageEntry> findReadme(List<PackageEntry> entries) {
        for (String candidate : readmeCandidates()) {
            Optional<PackageEntry> found = findRootFile(entries, candidate);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    /**
     * README 候选文件名，按优先级排列。
     *
     * <p>读包与读库两侧共用这一份清单：物化时按它挑快照，读取正文时按它定位成员文件，
     * 各自维护一份迟早会分叉（同一个版本"有 README"和"读不到 README"）。
     */
    public static List<String> readmeCandidates() {
        return List.of("README.md", "body.md", "README.MD", "README.markdown",
                "README", "body", "README.txt", "readme.txt");
    }

    public static int fileCount(List<PackageEntry> entries) {
        return entries.size();
    }

    public static long totalBytes(List<PackageEntry> entries) {
        long total = 0L;
        for (PackageEntry entry : entries) {
            total += entry.size();
        }
        return total;
    }

    /**
     * 按扩展名给出存储用的 MIME 类型。技能侧据此写 {@code skill_file.content_type}，
     * 插件侧据此写单文件对象；两侧共用一份表，避免同一后缀在不同链路得到不同结果。
     */
    public static String contentTypeOf(String path) {
        String lower = path == null ? "" : path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".py")) return "text/x-python";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".yaml") || lower.endsWith(".yml")) return "application/x-yaml";
        if (lower.endsWith(".txt")) return "text/plain";
        if (lower.endsWith(".md")) return "text/markdown";
        if (lower.endsWith(".html")) return "text/html";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".csv")) return "text/csv";
        if (lower.endsWith(".xml")) return "application/xml";
        if (lower.endsWith(".js") || lower.endsWith(".cjs") || lower.endsWith(".mjs")) return "text/javascript";
        if (lower.endsWith(".ts")) return "text/typescript";
        if (lower.endsWith(".sh") || lower.endsWith(".bash") || lower.endsWith(".zsh")) return "text/x-shellscript";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".ico")) return "image/x-icon";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".toml")) return "application/toml";
        return "application/octet-stream";
    }
}
