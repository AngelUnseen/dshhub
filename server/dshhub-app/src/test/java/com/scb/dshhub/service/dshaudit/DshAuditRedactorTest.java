package com.scb.dshhub.service.dshaudit;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class DshAuditRedactorTest {

    private final DshAuditRedactor redactor = new DshAuditRedactor();
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void redactsBearerHeaderCookieAndCredentialAssignments() {
        String input = "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload\n"
                + "Cookie: session=abc123; theme=dark\n"
                + "password=supersecret api_key: \"sk-live-123\"";
        String result = redactor.redact(input);
        assertThat(result).contains("Bearer " + DshAuditRedactor.MASK)
                .doesNotContain("eyJhbGciOiJIUzI1NiJ9")
                .doesNotContain("abc123")
                .doesNotContain("supersecret")
                .doesNotContain("sk-live-123");
    }

    @Test
    void masksTokenFieldsButKeepsTokenUsageMetrics() throws Exception {
        JsonNode original = mapper.readTree("""
                {"access_token":"tok-a","refreshToken":"tok-r","inputTokens":10,"outputTokens":20,
                 "reasoningTokens":3,"cacheReadTokens":5,"totalTokens":38,"count":7,"flag":true}
                """);
        JsonNode redacted = redactor.redact(original);
        assertThat(redacted.path("access_token").asText()).isEqualTo(DshAuditRedactor.MASK);
        assertThat(redacted.path("refreshToken").asText()).isEqualTo(DshAuditRedactor.MASK);
        assertThat(redacted.path("inputTokens").asLong()).isEqualTo(10);
        assertThat(redacted.path("outputTokens").asLong()).isEqualTo(20);
        assertThat(redacted.path("reasoningTokens").asLong()).isEqualTo(3);
        assertThat(redacted.path("cacheReadTokens").asLong()).isEqualTo(5);
        assertThat(redacted.path("totalTokens").asLong()).isEqualTo(38);
        assertThat(redacted.path("count").asLong()).isEqualTo(7);
        assertThat(redacted.path("flag").asBoolean()).isTrue();
    }

    @Test
    void redactsJsonSensitiveFieldsWithoutMutatingOriginal() throws Exception {
        JsonNode original = mapper.readTree("""
                {"text":"Bearer abc.def","apiKey":"sk-1","nested":{"password":"p@ss"},"safe":"ok"}
                """);
        JsonNode redacted = redactor.redact(original);
        assertThat(redacted.path("text").asText()).contains(DshAuditRedactor.MASK).doesNotContain("abc.def");
        assertThat(redacted.path("apiKey").asText()).isEqualTo(DshAuditRedactor.MASK);
        assertThat(redacted.path("nested").path("password").asText()).isEqualTo(DshAuditRedactor.MASK);
        assertThat(redacted.path("safe").asText()).isEqualTo("ok");
        assertThat(original.path("apiKey").asText()).isEqualTo("sk-1");
        assertThat(original.path("nested").path("password").asText()).isEqualTo("p@ss");
    }
}
