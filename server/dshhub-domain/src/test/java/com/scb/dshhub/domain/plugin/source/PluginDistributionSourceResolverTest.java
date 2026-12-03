package com.scb.dshhub.domain.plugin.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.PluginApiException;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.submit.PluginSubmissionSource;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 分发来源判定的四步顺序（design §8.1.1）——**红线**：抖动绝不降级到 git。
 *
 * <p>为什么这条必须单独测：降级看起来更"可用"，但它会让同一个 {@code name@version}
 * 在两次构建里给出两个不同的安装路径（第 41 代写 npm、第 42 代因一次 502 改写成 git），
 * 而 sha512 断言管不到"索引到底写了什么"这一层。
 */
class PluginDistributionSourceResolverTest {

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private static PluginVersion version(String value) {
        PluginVersion entity = new PluginVersion(1L, value, PluginSourceType.GIT,
                PluginSubmissionSource.FOLDER, "author-1");
        entity.setGitUrl("https://git.example.com/team/bar.git");
        entity.setGitCommit(COMMIT);
        return entity;
    }

    private static ProbeContext ctx() {
        return new ProbeContext(Duration.ofSeconds(20), 8);
    }

    private static PluginApiException npmError(String errorCode) {
        return new PluginApiException(errorCode, "plugin.error.npm", Map.of());
    }

    @Test
    @DisplayName("步骤 1：镜像里存在该版本 → Npm(registry)")
    void resolvesNpmWhenRegistryHasTheVersion() {
        NpmRegistryPort registry = mock(NpmRegistryPort.class);
        when(registry.resolveMetadata("bar", "1.0.0")).thenReturn(new NpmPackageMetadata(
                "bar", "1.0.0", Map.of(), "https://npm.example.com/bar/-/bar-1.0.0.tgz",
                "sha1", Map.of(), java.util.List.of()));
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(registry, "https://npm.example.com");

        DistributionSource resolved = resolver.resolve("bar", version("1.0.0"), ctx());

        assertThat(resolved).isInstanceOf(DistributionSource.Npm.class);
        assertThat(((DistributionSource.Npm) resolved).registryUrl()).isEqualTo("https://npm.example.com");
    }

    @Test
    @DisplayName("步骤 2：明确 404 且版本有 git 落点 → Git")
    void fallsBackToGitOnExplicit404() {
        NpmRegistryPort registry = mock(NpmRegistryPort.class);
        when(registry.resolveMetadata(anyString(), anyString()))
                .thenThrow(npmError("PLUGIN_NPM_PACKAGE_NOT_FOUND"));
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(registry, "https://npm.example.com");

        DistributionSource resolved = resolver.resolve("bar", version("1.0.0"), ctx());

        assertThat(resolved).isInstanceOf(DistributionSource.Git.class);
        assertThat(((DistributionSource.Git) resolved).commit()).isEqualTo(COMMIT);
    }

    @Test
    @DisplayName("步骤 3：5xx / 超时 / 401 / 429 → Unavailable，绝不降级到 git")
    void neverFallsBackOnUncertainAnswers() {
        for (String errorCode : java.util.List.of("PLUGIN_NPM_REGISTRY_UNREACHABLE",
                "PLUGIN_NPM_UNAUTHORIZED", "PLUGIN_NPM_REGISTRY_PUBLISH_FAILED")) {
            NpmRegistryPort registry = mock(NpmRegistryPort.class);
            when(registry.resolveMetadata(anyString(), anyString())).thenThrow(npmError(errorCode));
            DefaultPluginDistributionSourceResolver resolver =
                    new DefaultPluginDistributionSourceResolver(registry, "https://npm.example.com");

            DistributionSource resolved = resolver.resolve("bar", version("1.0.0"), ctx());

            assertThat(resolved).isInstanceOf(DistributionSource.Unavailable.class);
            assertThat(((DistributionSource.Unavailable) resolved).reasonCode()).isEqualTo(errorCode);
        }
    }

    @Test
    @DisplayName("步骤 4：404 且无 git 落点 → Unavailable(NO_ARTIFACT)")
    void reportsNoArtifactWhenNeitherSourceExists() {
        NpmRegistryPort registry = mock(NpmRegistryPort.class);
        when(registry.resolveMetadata(anyString(), anyString()))
                .thenThrow(npmError("PLUGIN_NPM_PACKAGE_NOT_FOUND"));
        PluginVersion withoutGit = new PluginVersion(1L, "1.0.0", PluginSourceType.NPM,
                PluginSubmissionSource.NPM, "author-1");
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(registry, "https://npm.example.com");

        DistributionSource resolved = resolver.resolve("bar", withoutGit, ctx());

        assertThat(resolved).isInstanceOf(DistributionSource.Unavailable.class);
        assertThat(((DistributionSource.Unavailable) resolved).reasonCode()).isEqualTo("NO_ARTIFACT");
    }

    @Test
    @DisplayName("同一 name@version 单次构建内只探一次（记忆化）")
    void probesEachVersionOncePerBuild() {
        NpmRegistryPort registry = mock(NpmRegistryPort.class);
        when(registry.resolveMetadata(anyString(), anyString()))
                .thenThrow(npmError("PLUGIN_NPM_PACKAGE_NOT_FOUND"));
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(registry, "https://npm.example.com");
        ProbeContext ctx = ctx();
        PluginVersion entity = version("1.0.0");

        resolver.resolve("bar", entity, ctx);
        resolver.resolve("bar", entity, ctx);
        resolver.resolve("bar", entity, ctx);

        verify(registry, times(1)).resolveMetadata("bar", "1.0.0");
    }

    @Test
    @DisplayName("registry 未配置 → Unavailable(REGISTRY_NOT_CONFIGURED)，不猜公网 npm")
    void failsClosedWhenRegistryIsNotConfigured() {
        NpmRegistryPort registry = mock(NpmRegistryPort.class);
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(registry, " ");

        DistributionSource resolved = resolver.resolve("bar", version("1.0.0"), ctx());

        assertThat(resolved).isInstanceOf(DistributionSource.Unavailable.class);
        assertThat(((DistributionSource.Unavailable) resolved).reasonCode())
                .isEqualTo("REGISTRY_NOT_CONFIGURED");
    }

    @Test
    @DisplayName("缺包名的 2 参调用 → Unavailable(PACKAGE_NAME_MISSING)，绝不猜来源")
    void reportsMissingPackageNameForTwoArgumentCall() {
        NpmRegistryPort registry = mock(NpmRegistryPort.class);
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(registry, "https://npm.example.com");

        DistributionSource resolved = resolver.resolve(version("1.0.0"), ctx());

        assertThat(resolved).isInstanceOf(DistributionSource.Unavailable.class);
        assertThat(((DistributionSource.Unavailable) resolved).reasonCode())
                .isEqualTo("PACKAGE_NAME_MISSING");
    }
}
