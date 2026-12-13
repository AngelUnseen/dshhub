package com.scb.dshhub.infra.plugin.redaction;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 把容器/宿主机路径与噪声从「给人看的失败原因」里摘掉。
 *
 * <p>扫描与构建两边共用：两处的原始原因都来自容器内的子进程输出，都包含
 * {@code /tmp/dshhub-plugin-scans/x/package} 这类绝对路径，都会被写进审计与界面。
 * 各写一份必然在长度与正则上漂移，界面上就会出现两种风格的同一句话。
 */
public final class PackageReasonRedactor {

    /** 单条原因的长度上限。 */
    public static final int MAX_PART_CHARS = 200;

    /** 整句上限（含前缀、指引）。 */
    public static final int MAX_REASON_CHARS = 400;

    /** 容器内绝对路径：{@code /tmp/dshhub-plugin-scans/x/package}、{@code C:\...}、{@code /work/build-x}。 */
    private static final Pattern ABSOLUTE_PATH = Pattern.compile(
            "(?:[A-Za-z]:\\\\[^\\s:,;\"]*|/(?:tmp|var|home|root|Users|opt|private|mnt|work|app)/[^\\s:,;\"]*)");

    private PackageReasonRedactor() {
    }

    /** 单条原因：去路径、去换行、截断。 */
    public static String part(String raw) {
        if (raw == null) {
            return "";
        }
        String text = ABSOLUTE_PATH.matcher(raw).replaceAll("<package>");
        text = text.replaceAll("[\\r\\n\\t]+", " ").trim();
        return text.length() > MAX_PART_CHARS ? text.substring(0, MAX_PART_CHARS) : text;
    }

    /**
     * 拼一句终态原因。
     *
     * @param prefix   句式前缀，例如 {@code "Plugin build failed: "}
     * @param parts    已经或即将被 {@link #part(String)} 处理的片段
     * @param fallback 片段全为空时的兜底描述
     * @param guidance 结尾的用户指引（可以为空串）
     */
    public static String reason(String prefix, List<String> parts, String fallback, String guidance) {
        StringBuilder result = new StringBuilder(prefix);
        int appended = 0;
        for (String part : parts) {
            String text = part(part);
            if (text.isBlank()) {
                continue;
            }
            if (appended > 0) {
                result.append("; ");
            }
            result.append(text);
            appended += 1;
        }
        if (appended == 0) {
            result.append(fallback);
        }
        if (guidance != null && !guidance.isBlank()) {
            result.append(guidance);
        }
        return result.length() > MAX_REASON_CHARS
                ? result.substring(0, MAX_REASON_CHARS)
                : result.toString();
    }
}
