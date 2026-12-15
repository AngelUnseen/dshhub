package com.scb.dshhub.infra.plugin.npm;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.infra.http.WebClientHttpClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * npm registry 代发客户端独立验证：Basic Auth 组装边界与 publish 的零网络前置失败。
 *
 * <p>元数据读取链路已移除，这里不再覆盖读路径。
 */
class NpmRegistryHttpClientQaProbeTest {

    private static final String REGISTRY_URL = "http://registry.qa-probe.test";

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("QA probe: Basic Auth encodes username:password in UTF-8 with colon/unicode preserved")
    void basicAuthEncodesCredentialsCorrectly() {
        assertDecoded("svc-user", "p@ss:word", "svc-user:p@ss:word");
        assertDecoded("服务账号", "密码123", "服务账号:密码123");
        assertDecoded("user", " spaced password ", "user: spaced password ");
        assertDecoded("a:b", "c", "a:b:c");
    }

    @Test
    @DisplayName("QA probe: any blank username/password yields empty header")
    void basicAuthIsEmptyForBlankCredentials() {
        String[][] cases = {
                {null, "pw"}, {"user", null}, {"", "pw"}, {"user", ""},
                {"   ", "pw"}, {"user", "   "}, {null, null}, {"", ""}, {"\t", " \n "}
        };
        for (String[] credentials : cases) {
            assertThat(headerFor(credentials[0], credentials[1]))
                    .as("username=[%s] password=[%s]", credentials[0], credentials[1])
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("QA probe: plaintext password never leaks outside the returned header value")
    void credentialsDoNotLeakOutsideHeader() {
        String password = "SuperSecret-LEAKCHECK-P@ss";
        NpmRegistryHttpClient adapter = newClient(
                REGISTRY_URL, "", "svc-user", password, "");

        String header = ReflectionTestUtils.invokeMethod(adapter, "authorizationHeaderValue");
        assertThat(header).doesNotContain(password).doesNotContain("svc-user");
        assertThat(adapter.toString()).doesNotContain(password).doesNotContain("svc-user");

        LocalizedDomainException error = org.assertj.core.api.Assertions.catchThrowableOfType(
                () -> adapter.publish(tempDir.resolve("absent.tgz"), "demo", "1.0.0"),
                LocalizedDomainException.class);
        assertThat(error).isNotNull();
        assertThat(error.details().toString()).doesNotContain(password).doesNotContain("svc-user");
        assertThat(error.getMessage()).doesNotContain(password);
    }

    @Test
    @DisplayName("QA probe: publish of a missing artifact fails before any outbound call")
    void publishFailsBeforeOutboundWhenArtifactIsMissing() {
        NpmRegistryHttpClient adapter = newClient(
                REGISTRY_URL, "", "svc-user", "svc-password", "");

        assertThatThrownBy(() -> adapter.publish(tempDir.resolve("package.tgz"), "demo", "1.0.0"))
                .isInstanceOf(LocalizedDomainException.class)
                .satisfies(thrown -> {
                    LocalizedDomainException error = (LocalizedDomainException) thrown;
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED");
                    assertThat(error.details())
                            .containsEntry("status", 0)
                            .containsEntry("retryable", false);
                });
    }

    private void assertDecoded(String username, String password, String expected) {
        String header = headerFor(username, password);
        assertThat(header).startsWith("Basic ");
        assertThat(new String(Base64.getDecoder().decode(header.substring("Basic ".length())),
                StandardCharsets.UTF_8)).isEqualTo(expected);
    }

    private String headerFor(String username, String password) {
        return ReflectionTestUtils.invokeMethod(
                newClient(REGISTRY_URL, "", username, password, ""),
                "authorizationHeaderValue");
    }
    private static NpmRegistryHttpClient newClient(String registryUrl, String publishUrl,
                                                   String username, String password, String token) {
        return new NpmRegistryHttpClient(new WebClientHttpClient(WebClient.builder().build()),
                registryUrl, publishUrl, username, password, token);
    }
}
