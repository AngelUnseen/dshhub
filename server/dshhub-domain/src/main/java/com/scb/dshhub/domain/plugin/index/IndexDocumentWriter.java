package com.scb.dshhub.domain.plugin.index;

import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.scb.dshhub.domain.plugin.metadata.LocalizedText;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Objects;

/**
 * {@code /dsh/index.json} 的**显式白名单 writer**（design §8.4 第 11 条、第 17 条）。
 *
 * <p>为什么不用 {@code ObjectMapper.writeValueAsString(dto)}：
 * <ol>
 *   <li>注解/反射式序列化会把新增字段悄悄放进协议——索引是 DSH 客户端契约，加字段必须是显式决定；</li>
 *   <li>它默认写 {@code null}，而索引协议要求"缺省即整键省略"；</li>
 *   <li>它无法保证键序稳定，导致同样的数据产出不同字节，ETag/304 与审计比对都不可靠。</li>
 * </ol>
 *
 * <p>因此本类逐键 {@code writeXxxField}，未在此声明的字段<b>结构上</b>无法进入索引，
 * 上传方式（{@code zip} / {@code folder}）也就无从泄漏（§8.4 第 17 条）。
 */
public final class IndexDocumentWriter {

    private static final JsonFactory FACTORY = new JsonFactory();

    /**
     * 序列化为 UTF-8 字节；调用方直接写对象存储，不经消息转换器二次编码（design §7.1）。
     *
     * @param document 索引文档
     * @return UTF-8 JSON 字节
     */
    public byte[] write(DshIndexDocument document) {
        Objects.requireNonNull(document, "document must not be null");
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        try (JsonGenerator generator = FACTORY.createGenerator(out, JsonEncoding.UTF8)) {
            writeDocument(generator, document);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to serialize the plugin index", e);
        }
        return out.toByteArray();
    }

    private void writeDocument(JsonGenerator generator, DshIndexDocument document) throws IOException {
        generator.writeStartObject();
        generator.writeNumberField("format", document.format());

        generator.writeFieldName("title");
        writeLocalized(generator, document.title());

        if (document.description() != null && !document.description().isBlank()) {
            generator.writeFieldName("description");
            writeLocalized(generator, document.description());
        }

        generator.writeFieldName("metadata");
        generator.writeStartObject();
        generator.writeFieldName("categories");
        generator.writeStartArray();
        for (DshIndexCategory category : document.categories()) {
            writeCategory(generator, category);
        }
        generator.writeEndArray();
        generator.writeEndObject();

        generator.writeFieldName("plugins");
        generator.writeStartArray();
        for (DshIndexPlugin plugin : document.plugins()) {
            writePlugin(generator, plugin);
        }
        generator.writeEndArray();

        generator.writeEndObject();
    }

    private void writeCategory(JsonGenerator generator, DshIndexCategory category) throws IOException {
        generator.writeStartObject();
        generator.writeStringField("id", category.id());
        generator.writeFieldName("title");
        writeLocalized(generator, category.title());
        generator.writeEndObject();
    }

    private void writePlugin(JsonGenerator generator, DshIndexPlugin plugin) throws IOException {
        generator.writeStartObject();
        generator.writeStringField("name", plugin.name());

        generator.writeFieldName("title");
        writeLocalized(generator, plugin.title());

        if (plugin.description() != null && !plugin.description().isBlank()) {
            generator.writeFieldName("description");
            writeLocalized(generator, plugin.description());
        }
        if (hasText(plugin.icon())) {
            generator.writeStringField("icon", plugin.icon());
        }
        if (hasText(plugin.author())) {
            generator.writeStringField("author", plugin.author());
        }
        if (hasText(plugin.homepage())) {
            generator.writeStringField("homepage", plugin.homepage());
        }
        if (hasText(plugin.repositoryUrl())) {
            generator.writeFieldName("repository");
            generator.writeStartObject();
            generator.writeStringField("url", plugin.repositoryUrl());
            generator.writeEndObject();
        }
        // 主标签缺失时整个 metadata.category 省略（不写空串、不写占位）。
        if (hasText(plugin.category())) {
            generator.writeFieldName("metadata");
            generator.writeStartObject();
            generator.writeStringField("category", plugin.category());
            generator.writeEndObject();
        }

        generator.writeFieldName("versions");
        generator.writeStartArray();
        for (DshIndexVersion version : plugin.versions()) {
            writeVersion(generator, version);
        }
        generator.writeEndArray();

        generator.writeEndObject();
    }

    private void writeVersion(JsonGenerator generator, DshIndexVersion version) throws IOException {
        generator.writeStartObject();
        generator.writeStringField("version", version.version());
        if (version.publishTimestamp() != null) {
            generator.writeNumberField("publishTimestamp", version.publishTimestamp());
        }
        if (hasText(version.enginesDsh())) {
            generator.writeFieldName("engines");
            generator.writeStartObject();
            generator.writeStringField("dsh", version.enginesDsh());
            generator.writeEndObject();
        }
        generator.writeFieldName("source");
        generator.writeStartObject();
        generator.writeStringField("type", version.source().type());
        if (version.source().isNpm() && hasText(version.source().registry())) {
            generator.writeStringField("registry", version.source().registry());
        }
        if (version.source().isGit()) {
            if (hasText(version.source().url())) {
                generator.writeStringField("url", version.source().url());
            }
            if (hasText(version.source().commit())) {
                generator.writeStringField("commit", version.source().commit());
            }
        }
        generator.writeEndObject();
        generator.writeEndObject();
    }

    /**
     * 四语言文案：缺语言的键<b>整键省略</b>；{@code en} 缺失时不写占位值，
     * 由 §8.4 第 3 条的校验去拦住构建。
     */
    static void writeLocalized(JsonGenerator generator, LocalizedText text) throws IOException {
        generator.writeStartObject();
        writeIfPresent(generator, "zh", text.zh());
        writeIfPresent(generator, "en", text.en());
        writeIfPresent(generator, "ko", text.ko());
        writeIfPresent(generator, "ru", text.ru());
        generator.writeEndObject();
    }

    /** 版本号 / 标签清单的稳定顺序工具：按上架时间倒序、同时间按版本号倒序。 */
    static List<DshIndexVersion> sortedVersions(List<DshIndexVersion> versions) {
        return versions.stream()
                .sorted((left, right) -> {
                    long leftTs = left.publishTimestamp() == null ? Long.MIN_VALUE : left.publishTimestamp();
                    long rightTs = right.publishTimestamp() == null ? Long.MIN_VALUE : right.publishTimestamp();
                    if (leftTs != rightTs) {
                        return Long.compare(rightTs, leftTs);
                    }
                    return right.version().compareTo(left.version());
                })
                .toList();
    }

    private static void writeIfPresent(JsonGenerator generator, String field, String value) throws IOException {
        if (hasText(value)) {
            generator.writeStringField(field, value);
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
