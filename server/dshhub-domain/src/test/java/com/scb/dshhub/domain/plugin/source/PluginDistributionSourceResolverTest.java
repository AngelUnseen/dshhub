package com.scb.dshhub.domain.plugin.source;

import static org.assertj.core.api.Assertions.assertThat;

import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionStatus;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 分发来源判定以<b>本地库</b>为准（design §8.1.1）。
 *
 * <p>这里不再有"registry 抖动不许降级"那组用例——判据已经不看 registry。要钉住的是三件事：
 * 已上架即 {@code Npm}、未上架一律不可分发、registry 未配置仍然 fail closed。
 *
 * <p>为什么未上架必须是 {@code Unavailable} 而不是"去 registry 问问看"：私服配了上游代理，
 * 公共 npm 上同名同版本会让一个平台从未发布过的版本被判成可安装，字节却来自公网。
 */
class PluginDistributionSourceResolverTest {

    private static final String REGISTRY = "https://npm.example.com";

    private static PluginVersion version(String value, PluginVersionStatus status) {
        PluginVersion entity = new PluginVersion(1L, value, PluginSourceType.GIT,
                PluginSubmitSource.FOLDER, "author-1");
        entity.setGitUrl("https://git.example.com/team/bar.git");
        entity.setGitCommit("0123456789abcdef0123456789abcdef01234567");
        entity.setStatus(status);
        return entity;
    }

    private static PluginVersion published(String value) {
        return version(value, PluginVersionStatus.PUBLISHED);
    }

    private static ProbeContext ctx() {
        return new ProbeContext(Duration.ofSeconds(20), 8);
    }

    private static String reason(DistributionSource source) {
        assertThat(source).isInstanceOf(DistributionSource.Unavailable.class);
        return ((DistributionSource.Unavailable) source).reasonCode();
    }

    @Test
    @DisplayName("版本已上架 → Npm(registry)，不需要任何外部调用")
    void resolvesNpmWhenTheVersionIsPublished() {
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(REGISTRY);

        DistributionSource resolved = resolver.resolve("bar", published("1.0.0"), ctx());

        assertThat(resolved).isInstanceOf(DistributionSource.Npm.class);
        assertThat(((DistributionSource.Npm) resolved).registryUrl()).isEqualTo(REGISTRY);
        assertThat(((DistributionSource.Npm) resolved).packageName()).isEqualTo("bar");
        assertThat(((DistributionSource.Npm) resolved).version()).isEqualTo("1.0.0");
    }

    @Test
    @DisplayName("registry 尾斜杠被归一，安装坐标不会拼出双斜杠")
    void normalizesTrailingSlashOfTheRegistry() {
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(REGISTRY + "/");

        DistributionSource resolved = resolver.resolve("bar", published("1.0.0"), ctx());

        assertThat(((DistributionSource.Npm) resolved).registryUrl()).isEqualTo(REGISTRY);
    }

    @Test
    @DisplayName("未上架的版本一律不可分发：镜像里恰好有同名同版本也不算数")
    void unavailableWhenTheVersionIsNotPublished() {
        for (PluginVersionStatus status : PluginVersionStatus.values()) {
            if (status == PluginVersionStatus.PUBLISHED) {
                continue;
            }
            DefaultPluginDistributionSourceResolver resolver =
                    new DefaultPluginDistributionSourceResolver(REGISTRY);

            DistributionSource resolved = resolver.resolve("bar", version("1.0.0", status), ctx());

            assertThat(reason(resolved))
                    .as("status=%s", status)
                    .isEqualTo(DefaultPluginDistributionSourceResolver.NOT_PUBLISHED);
        }
    }

    @Test
    @DisplayName("git 提交来源的版本同样不退到 git：没上架就等于不可分发")
    void gitSourcedVersionNeverFallsBackToGit() {
        // 版本本身带着 git_url + git_commit（收敛前会渲染成 git 安装命令），收敛后一律忽略。
        PluginVersion gitVersion = version("1.0.0", PluginVersionStatus.UPLOADED);
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(REGISTRY);

        DistributionSource resolved = resolver.resolve("bar", gitVersion, ctx());

        assertThat(reason(resolved)).isEqualTo(DefaultPluginDistributionSourceResolver.NOT_PUBLISHED);
    }

    @Test
    @DisplayName("registry 未配置 → Unavailable(REGISTRY_NOT_CONFIGURED)，不猜公网 npm")
    void failsClosedWhenRegistryIsNotConfigured() {
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(" ");

        DistributionSource resolved = resolver.resolve("bar", published("1.0.0"), ctx());

        assertThat(reason(resolved)).isEqualTo("REGISTRY_NOT_CONFIGURED");
    }

    @Test
    @DisplayName("缺包名的 2 参调用 → Unavailable(PACKAGE_NAME_MISSING)，绝不猜来源")
    void reportsMissingPackageNameForTwoArgumentCall() {
        DefaultPluginDistributionSourceResolver resolver =
                new DefaultPluginDistributionSourceResolver(REGISTRY);

        DistributionSource resolved = resolver.resolve(published("1.0.0"), ctx());

        assertThat(reason(resolved)).isEqualTo("PACKAGE_NAME_MISSING");
    }
}
