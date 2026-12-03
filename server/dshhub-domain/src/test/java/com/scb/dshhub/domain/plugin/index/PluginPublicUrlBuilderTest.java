package com.scb.dshhub.domain.plugin.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** URL 拼装（design §4.4 子路径一行、§8.4 第 13 条）。 */
class PluginPublicUrlBuilderTest {

    @Test
    @DisplayName("根部署：所有 URL 不带多余斜杠")
    void buildsRootDeploymentUrls() {
        PluginPublicUrlBuilder urls = new PluginPublicUrlBuilder("https://hub.example.com", "/");

        assertThat(urls.detailUrl("team", "bar")).isEqualTo("https://hub.example.com/plugins/team/bar");
        assertThat(urls.installDocUrl("team", "bar", "1.2.3"))
                .isEqualTo("https://hub.example.com/dsh/install/team/bar/1.2.3.md");
        assertThat(urls.installDocLatestUrl("team", "bar"))
                .isEqualTo("https://hub.example.com/dsh/install/team/bar.md");
        assertThat(urls.indexUrl()).isEqualTo("https://hub.example.com/dsh/index.json");
        assertThat(urls.installIndexDocUrl()).isEqualTo("https://hub.example.com/dsh/install/index.md");
    }

    @Test
    @DisplayName("子路径部署：base path 同时出现在详情页与 /dsh/ 路径上")
    void buildsSubPathDeploymentUrls() {
        PluginPublicUrlBuilder urls = new PluginPublicUrlBuilder("https://hub.example.com/", "/market/");

        assertThat(urls.detailUrl("team", "bar"))
                .isEqualTo("https://hub.example.com/market/plugins/team/bar");
        assertThat(urls.installDocUrl("team", "bar", "1.2.3"))
                .isEqualTo("https://hub.example.com/market/dsh/install/team/bar/1.2.3.md");
        assertThat(urls.indexUrl()).isEqualTo("https://hub.example.com/market/dsh/index.json");
    }

    @Test
    @DisplayName("base url 未配置：任何绝对 URL 都无法产出（构建必须失败，不能写相对 homepage）")
    void refusesToBuildRelativeHomepageWithoutBaseUrl() {
        PluginPublicUrlBuilder urls = new PluginPublicUrlBuilder("", "/");

        assertThatThrownBy(() -> urls.detailUrl("team", "bar"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dshhub.public.base-url");
    }

    @Test
    @DisplayName("拒绝带凭据或查询串的 base url")
    void rejectsUntrustedBaseUrl() {
        assertThat(new PluginPublicUrlBuilder("https://user:pass@hub.example.com", "/").publicBaseUrl())
                .isNull();
        assertThat(new PluginPublicUrlBuilder("https://hub.example.com?x=1", "/").publicBaseUrl())
                .isNull();
        assertThat(new PluginPublicUrlBuilder("ftp://hub.example.com", "/").publicBaseUrl()).isNull();
    }

    @Test
    @DisplayName("相对路径转绝对 URL：已是绝对 URL 时原样返回")
    void resolvesRelativePaths() {
        PluginPublicUrlBuilder urls = new PluginPublicUrlBuilder("https://hub.example.com", "/");
        assertThat(urls.resolve("dsh/icons/0123456789abcdef.svg"))
                .isEqualTo("https://hub.example.com/dsh/icons/0123456789abcdef.svg");
        assertThat(urls.resolve("https://cdn.example.com/a.png"))
                .isEqualTo("https://cdn.example.com/a.png");
    }
}
