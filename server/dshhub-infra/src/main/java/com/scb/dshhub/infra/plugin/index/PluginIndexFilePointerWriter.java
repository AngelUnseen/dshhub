package com.scb.dshhub.infra.plugin.index;

import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.scb.dshhub.domain.plugin.PluginMarketContract;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Objects;

/**
 * {@code plugin-index/current.json} 的 writer（design §8.3）。
 *
 * <p>键序固定为 {@link PluginMarketContract#INDEX_POINTER_FIELDS}：指针是运维回退的
 * 唯一审计对象，键序变化会让"人肉 diff 前后两份指针"变成噪音。{@code previous} 为
 * {@code null} 时整键省略（首份索引没有上一代）。
 */
public final class PluginIndexFilePointerWriter {

    private static final JsonFactory FACTORY = new JsonFactory();

    public byte[] write(PluginIndexFilePointer pointer) {
        Objects.requireNonNull(pointer, "pointer must not be null");
        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        try (JsonGenerator generator = FACTORY.createGenerator(out, JsonEncoding.UTF8)) {
            generator.writeStartObject();
            generator.writeNumberField("format", pointer.format());
            generator.writeNumberField("gen", pointer.gen());
            generator.writeStringField("key", pointer.key());
            generator.writeStringField("sha256", pointer.sha256());
            generator.writeNumberField("size", pointer.size());
            generator.writeStringField("builtAt", pointer.builtAt() == null
                    ? "" : pointer.builtAt().toString());
            if (pointer.previous() != null && !pointer.previous().isBlank()) {
                generator.writeStringField("previous", pointer.previous());
            }
            generator.writeEndObject();
        } catch (IOException e) {
            throw new UncheckedIOException("failed to serialize the plugin index pointer", e);
        }
        return out.toByteArray();
    }
}
