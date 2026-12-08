package com.scb.dshhub.domain.plugin.source;

import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;


import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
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
                PluginSubmitSource.FOLDER, "author-1");
        entity.setGitUrl("https://git.example.com/team/bar.git");
        entity.setGitCommit(COMMIT);
        return entity;
    }

    private static ProbeContext ctx() {
        return new ProbeContext(Duration.ofSeconds(20), 8);
    }

    private static LocalizedDomainException npmError(String errorCode) {
        // 解析器只按 errorCode 分支，测试不关心具体状态；用 503 家族承载动态码即可。
        return new DomainUnavailableException("plugin.error.npm", errorCode, Map.of());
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
    @DisplayName("明确 404 → Unavailable(NOT_PUBLISHED)：代发未完成，不再退到 git")
    void explicit404MeansThePublicationIsNotDone() {
        NpmRegistryPort registry = mock(NpmRegistryPort.class);
        when(registry.resolveMetadata(anyString(), anyString()))
                .thenThrow(npmError("PLUGIN_NPM_PACKAGE_NOT_FOUND"));
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(registry, "https://npm.example.com");

        DistributionSource resolved = resolver.resolve("bar", version("1.0.0"), ctx());

        // 四种提交来源收敛为 npm 分发：镜像里查不到就是"代发没成功"，索引侧不得写 git 地址。
        assertThat(resolved).isInstanceOf(DistributionSource.Unavailable.class);
        assertThat(((DistributionSource.Unavailable) resolved).reasonCode())
                .isEqualTo(DefaultPluginDistributionSourceResolver.NOT_PUBLISHED);
    }

    @Test
    @DisplayName("步骤 3：5xx / 超时 / 401 / 429 → Unavailable，绝不降级")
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
    @DisplayName("git 提交来源的版本同样不退到 git：镜像里没有就等于不可分发")
    void gitSourcedVersionNeverFallsBackToGit() {
        NpmRegistryPort registry = mock(NpmRegistryPort.class);
        when(registry.resolveMetadata(anyString(), anyString()))
                .thenThrow(npmError("PLUGIN_NPM_PACKAGE_NOT_FOUND"));
        // 版本本身带着 git_url + git_commit（收敛前会渲染成 git 安装命令），收敛后一律忽略。
        PluginVersion gitVersion = new PluginVersion(1L, "1.0.0", PluginSourceType.GIT,
                PluginSubmitSource.GIT, "author-1");
        gitVersion.setGitUrl("git@git.corp:team/bar.git");
        gitVersion.setGitCommit(COMMIT);
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(registry, "https://npm.example.com");

        DistributionSource resolved = resolver.resolve("bar", gitVersion, ctx());

        assertThat(resolved).isInstanceOf(DistributionSource.Unavailable.class);
        assertThat(((DistributionSource.Unavailable) resolved).reasonCode())
                .isEqualTo(DefaultPluginDistributionSourceResolver.NOT_PUBLISHED);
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
