package com.scb.dshhub.domain.plugin.scan;

/**
 * scanner 契约里的 {@code spec} 字段（design §9.1）。
 *
 * <p>npm / zip / folder 三种来源在扫描器眼里都是"已规范化的 npm 包"，因此共用
 * {@code npm:{name}@{version}}；git 来源用 {@code git+{url}#{commit}}。
 * 字符串只有这一个来源，避免各调用方拼出不同形态导致报告无法比对。
 */
public final class PluginScanSpec {

    private PluginScanSpec() {
    }

    public static String npm(String packageName, String version) {
        requireNonBlank(packageName, "packageName");
        requireNonBlank(version, "version");
        return "npm:" + packageName + "@" + version;
    }

    public static String git(String repositoryUrl, String commit) {
        requireNonBlank(repositoryUrl, "repositoryUrl");
        requireNonBlank(commit, "commit");
        return "git+" + repositoryUrl + "#" + commit;
    }

    private static void requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}
