package com.scb.dshhub.infra.plugin.npm;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.infra.http.WebClientHttpClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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
 * npm registry 适配器契约：读取侧强制匿名（PRD v2.22 §6.2 / design §11.4），写入侧账密单独组装
 * Basic Auth 头（design §3.3）。
 *
 * <p>tarball 下载路径当前未启用已删除；本测试覆盖写入侧凭据组装、鉴权头边界与
 * publish 的前置 fail-closed 行为。
 */
class NpmRegistryHttpClientTest {

    private static final String REGISTRY_URL = "http://registry.test";

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("write credentials produce a Basic Auth header that decodes back to username:password")
    void authorizationHeaderValueUsesBasicAuth() {
        NpmRegistryHttpClient adapter = newClient(REGISTRY_URL, "", "svc-user", "p@ss:word", "");

        String header = ReflectionTestUtils.invokeMethod(adapter, "authorizationHeaderValue");

        assertThat(header).startsWith("Basic ");
        String decoded = new String(
                Base64.getDecoder().decode(header.substring("Basic ".length())), StandardCharsets.UTF_8);
        assertThat(decoded).isEqualTo("svc-user:p@ss:word");
    }

    @Test
    @DisplayName("missing either credential means no write credentials and yields an empty header")
    void authorizationHeaderValueIsEmptyWhenCredentialsIncomplete() {
        assertThat(headerFor(null, "pw")).isEmpty();
        assertThat(headerFor("user", null)).isEmpty();
        assertThat(headerFor("", "pw")).isEmpty();
        assertThat(headerFor("user", "")).isEmpty();
        assertThat(headerFor("   ", "pw")).isEmpty();
        assertThat(headerFor("user", "  ")).isEmpty();
        assertThat(headerFor(null, null)).isEmpty();
    }

    @Test
    @DisplayName("requireConfigured fails closed unless both the publish channel and read base URL are configured")
    void requireConfiguredChecksPublishChannelAndRegistryUrl() {
        assertThatThrownBy(() -> newClient("", "", "svc-user", "svc-password", "")
                .requireConfigured())
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("PLUGIN_NPM_REGISTRY_UNREACHABLE"));
        assertThatThrownBy(() -> newClient("", "http://write.test", "svc-user", "svc-password", "")
                .requireConfigured())
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode()).isEqualTo("PLUGIN_NPM_REGISTRY_UNREACHABLE"));
        assertThatCode(() -> newClient(REGISTRY_URL, " ", "svc-user", "svc-password", "")
                .requireConfigured())
                .doesNotThrowAnyException();
        assertThatCode(() -> newClient(REGISTRY_URL, "", "svc-user", "svc-password", "")
                .requireConfigured())
                .doesNotThrowAnyException();
        assertThatCode(() -> newClient(REGISTRY_URL, "http://write.test", "svc-user", "svc-password", "")
                .requireConfigured())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("publish refuses a staged artifact that is missing before touching the network")
    void publishRejectsMissingArtifact() {
        NpmRegistryHttpClient adapter = newClient(REGISTRY_URL, "", "svc-user", "svc-password", "");

        assertThatThrownBy(() -> adapter.publish(tempDir.resolve("package.tgz"), "demo", "1.0.0"))
                .isInstanceOfSatisfying(LocalizedDomainException.class,
                        error -> assertThat(error.errorCode())
                                .isEqualTo("PLUGIN_NPM_REGISTRY_PUBLISH_FAILED"));
    }

    private String headerFor(String username, String password) {
        return ReflectionTestUtils.invokeMethod(newClient(REGISTRY_URL, "", username, password, ""),
                "authorizationHeaderValue");
    }

    private static NpmRegistryHttpClient newClient(String registryUrl, String publishUrl,
                                                   String username, String password, String token) {
        return new NpmRegistryHttpClient(new WebClientHttpClient(WebClient.builder().build()),
                registryUrl, publishUrl, username, password, token);
    }
}
