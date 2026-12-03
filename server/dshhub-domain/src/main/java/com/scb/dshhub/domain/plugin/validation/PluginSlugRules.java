package com.scb.dshhub.domain.plugin.validation;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 由 npm 包名派生 {@code plugin.slug}。
 *
 * <p>design 没有定义 slug 的生成规则（只要求 {@code (namespace_id, slug)} 在
 * {@code name_released_at IS NULL} 时唯一），这里取最小可判定规则：
 * scoped 包取 {@code /} 之后的段，其余保持原名，再规范化为 64 字符内的
 * {@code [a-z0-9-]}。规则集中在此一处，避免受理与后续治理各自拼串。
 */
public final class PluginSlugRules {

    public static final int MAX_SLUG_LENGTH = 64;

    private static final Pattern INVALID_CHARS = Pattern.compile("[^a-z0-9-]+");

    private PluginSlugRules() {
    }

    public static String fromPackageName(String packageName) {
        if (packageName == null || packageName.isBlank()) {
            throw new IllegalArgumentException("packageName must not be blank");
        }
        String trimmed = packageName.trim();
        int slash = trimmed.lastIndexOf('/');
        String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        String normalized = Normalizer.normalize(base, Normalizer.Form.NFKD)
                .toLowerCase(Locale.ROOT);
        normalized = INVALID_CHARS.matcher(normalized).replaceAll("-");
        normalized = normalized.replaceAll("^-+", "").replaceAll("-+$", "");
        if (normalized.isBlank()) {
            throw new IllegalArgumentException("packageName yields an empty slug: " + packageName);
        }
        return normalized.length() <= MAX_SLUG_LENGTH
                ? normalized
                : normalized.substring(0, MAX_SLUG_LENGTH).replaceAll("-+$", "");
    }
}
