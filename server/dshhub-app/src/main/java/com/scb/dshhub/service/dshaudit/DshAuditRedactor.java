package com.scb.dshhub.service.dshaudit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 读时投影脱敏：对文本中的 Bearer / Authorization / Cookie / 凭据赋值与 JSON 敏感字段打码。
 *
 * <p>原始 ZIP 始终保留在对象存储中，脱敏只作用于接口返回的数据，不改写归档。
 */
@Component
public class DshAuditRedactor {

    public static final String MASK = "••••••";

    private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern HEADER_LINE = Pattern.compile(
            "(?i)\\b(authorization|cookie|set-cookie|x-auth-token)\\s*[:=]\\s*(Bearer\\s+)?[^\r\n,;]+");
    private static final Pattern ASSIGNMENT = Pattern.compile(
            "(?i)\\b(password|passwd|secret|api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|token)\\b"
                    + "\\s*([\"']?[:=][\"']?)\\s*(\"[^\"]*\"|'[^']*'|[^\\s,;}\\]]+)");
    private static final Pattern SENSITIVE_FIELD = Pattern.compile(
            "(?i)(?:.*(password|passwd|secret|api[_-]?key|authorization|cookie)|[a-z0-9_-]*token)");

    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = BEARER.matcher(text).replaceAll("Bearer " + MASK);
        java.util.regex.Matcher headerMatcher = HEADER_LINE.matcher(result);
        StringBuffer masked = new StringBuffer();
        while (headerMatcher.find()) {
            String bearerPrefix = headerMatcher.group(2) != null ? headerMatcher.group(2) : "";
            headerMatcher.appendReplacement(masked,
                    java.util.regex.Matcher.quoteReplacement(
                            headerMatcher.group(1) + ": " + bearerPrefix + MASK));
        }
        headerMatcher.appendTail(masked);
        result = masked.toString();
        result = ASSIGNMENT.matcher(result).replaceAll("$1$2" + MASK);
        return result;
    }

    /** 返回脱敏后的深拷贝，不修改输入节点（缓存中的事件必须保持不可变）。 */
    public JsonNode redact(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        if (node.isTextual()) {
            return JsonNodeFactory.instance.textNode(redact(node.asText()));
        }
        if (node.isArray()) {
            ArrayNode copy = JsonNodeFactory.instance.arrayNode();
            for (JsonNode child : node) {
                copy.add(redact(child));
            }
            return copy;
        }
        if (node.isObject()) {
            ObjectNode copy = JsonNodeFactory.instance.objectNode();
            node.fields().forEachRemaining(entry -> {
                if (SENSITIVE_FIELD.matcher(entry.getKey()).matches()) {
                    copy.put(entry.getKey(), MASK);
                } else {
                    copy.set(entry.getKey(), redact(entry.getValue()));
                }
            });
            return copy;
        }
        return node.deepCopy();
    }
}
