package com.scb.dshhub.repository;

import com.scb.dshhub.domain.plugin.Plugin;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class PluginPageSelection {
    static final int MAX_PAGE_SIZE = 48;
    private static final int MAX_KEYWORD_LENGTH = 200;

    private PluginPageSelection() {}

    static List<Plugin> filterByKeyword(List<Plugin> plugins, String keyword) {
        String needle = normalizeKeyword(keyword);
        if (needle.isEmpty()) {
            return plugins;
        }
        List<Plugin> matches = new ArrayList<>();
        for (Plugin plugin : plugins) {
            if (contains(plugin.getPackageName(), needle)
                    || contains(plugin.getSlug(), needle)
                    || contains(plugin.getTitleZh(), needle)
                    || contains(plugin.getTitleEn(), needle)
                    || contains(plugin.getSummaryZh(), needle)
                    || contains(plugin.getSummaryEn(), needle)) {
                matches.add(plugin);
            }
        }
        return matches;
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String normalizeKeyword(String keyword) {
        if (keyword == null) {
            return "";
        }
        String trimmed = keyword.trim().toLowerCase(Locale.ROOT);
        if (trimmed.length() <= MAX_KEYWORD_LENGTH) {
            return trimmed;
        }
        return trimmed.substring(0, MAX_KEYWORD_LENGTH);
    }

    static List<Plugin> slice(List<Plugin> ordered, int page, int size) {
        long from = (long) page * size;
        if (from >= ordered.size()) {
            return List.of();
        }
        int start = (int) from;
        int end = Math.min(start + size, ordered.size());
        return ordered.subList(start, end);
    }

    static int clampSize(int size, int defaultSize) {
        if (size <= 0) {
            return defaultSize;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }
}
