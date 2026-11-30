package com.iflytek.dshhub.domain.plugin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

/** 插件实体 JSONB 快照列的序列化小工具，仅在本包内使用。 */
final class MetadataJson {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MetadataJson() {
    }

    static String serialize(Map<String, Object> value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("metadata snapshot is not JSON serializable", e);
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        try {
            return MAPPER.readValue(raw, Map.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("corrupted metadata snapshot", e);
        }
    }
}
