package com.scb.dshhub.domain.plugin.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 安装文档模板（{@code PRD §5.3} 7 段、design §4.5）。
 *
 * <p>四条不能松的口径：
 * <ol>
 *   <li>7 段按固定顺序出现；</li>
 *   <li>安装命令逐字符等于 {@code dsh plugin --profile <profile> add {name}@{version}}，
 *       且版本段与路径里的 {@code {version}} 一致；</li>
 *   <li>全文无 Token / 账密 / registry 凭据；</li>
 *   <li>全文无能力摘要 / 风险摘要 / 裁决（用户侧本期不展示披露）。</li>
 * </ol>
 */
class PluginInstallDocRendererTest {

    private static final Pattern CREDENTIALS =
            Pattern.compile("(?i)(token|password|passwd|secret|_auth|credentials)");

    private final PluginInstallDocRenderer renderer = new PluginInstallDocRenderer();

    private static PluginInstallDocRenderer.InstallDoc gitDoc() {
        return new PluginInstallDocRenderer.InstallDoc(
                "示例站", "team", "bar", "@team/bar", "1.2.3", ">=1.0.0",
                DshIndexSource.git("https://git.example.com/team/bar.git",
                        "0123456789abcdef0123456789abcdef01234567"),
                "https://hub.example.com/dsh/install/team/bar/1.2.3.md",
                "https://hub.example.com/plugins/team/bar");
    }

    @Test
    @DisplayName("7 段按固定顺序出现")
    void rendersSevenSectionsInOrder() {
        String markdown = renderer.render(gitDoc());

        int previous = -1;
        for (String section : PluginInstallDocTemplate.SECTION_ORDER) {
            int index = markdown.indexOf(section);
            assertThat(index).as("missing section: %s", section).isGreaterThan(previous);
            previous = index;
        }
        assertThat(PluginInstallDocTemplate.SECTION_ORDER).hasSize(7);
    }

    @Test
    @DisplayName("安装命令逐字符固定，版本段与页面版本一致")
    void rendersTheFixedInstallCommand() {
        String markdown = renderer.render(gitDoc());

        assertThat(markdown).contains(
                "dsh plugin --profile <profile> add @team/bar@1.2.3");
        // 命令与提示段都不再出现 --ignore-scripts（安装脚本按 npm 默认语义执行）。
        assertThat(markdown).doesNotContain("--ignore-scripts");
        // 版本只出现 1.2.3，不出现"最新/建议"这类模糊版本。
        assertThat(markdown).doesNotContain("latest");
    }

    @Test
    @DisplayName("来源只写 npm / git，不泄漏内部主机名之外的凭据")
    void describesSourceWithoutCredentials() {
        String npmMarkdown = renderer.render(new PluginInstallDocRenderer.InstallDoc(
                "示例站", "team", "bar", "@team/bar", "1.2.3", null,
                DshIndexSource.npm("https://npm.example.com"),
                "https://hub.example.com/dsh/install/team/bar/1.2.3.md",
                "https://hub.example.com/plugins/team/bar"));
        assertThat(npmMarkdown).contains("来源：npm 软件包");
        assertThat(npmMarkdown).doesNotContain("https://npm.example.com");

        String gitMarkdown = renderer.render(gitDoc());
        assertThat(gitMarkdown).contains("Git 仓库 https://git.example.com/team/bar.git");
        assertThat(gitMarkdown).contains("0123456789abcdef0123456789abcdef01234567");
    }

    @Test
    @DisplayName("全文不含凭据、能力/风险摘要、裁决字样")
    void containsNoSecretsAndNoDisclosure() {
        String markdown = renderer.render(gitDoc());

        assertThat(CREDENTIALS.matcher(markdown).find()).isFalse();
        assertThat(markdown)
                .doesNotContain("能力清单")
                .doesNotContain("风险摘要")
                .doesNotContain("裁决")
                .doesNotContain("红线")
                .doesNotContain("代发")
                .doesNotContain("内部源")
                .doesNotContain("私服")
                .doesNotContain("推送");
    }

    @Test
    @DisplayName("⑦ 段逐字包含 PRD §5.3 的固定句（匿名只读 / 无需凭据 / 联系管理员）")
    void section7CarriesTheFixedNoticeVerbatim() {
        String markdown = renderer.render(gitDoc());

        // 逐字，不改写、不翻译、不拆句：这句是用户遇到权限错误时的唯一指引。
        assertThat(markdown).contains(
                "本站的包分发地址已开放匿名只读，无需配置凭据；若报权限错误请联系管理员");
        // 且必须落在 ⑦ 段里，而不是被塞进别的段。
        int section7 = markdown.indexOf(PluginInstallDocTemplate.SECTION_TROUBLESHOOTING);
        int notice = markdown.indexOf("本站的包分发地址已开放匿名只读");
        assertThat(section7).isGreaterThanOrEqualTo(0);
        assertThat(notice).isGreaterThan(section7);
    }

    @Test
    @DisplayName("engines 未声明时整行省略，不写「未声明」")
    void omitsEnginesLineWhenUndeclared() {
        String markdown = renderer.render(new PluginInstallDocRenderer.InstallDoc(
                "示例站", "team", "bar", "@team/bar", "1.2.3", null,
                DshIndexSource.npm("https://npm.example.com"),
                "https://hub.example.com/dsh/install/team/bar/1.2.3.md", null));

        assertThat(markdown).doesNotContain("适用 DSH 版本");
        assertThat(markdown).doesNotContain("未声明");
    }

    @Test
    @DisplayName("index.md：前 50 个插件 + 超出时指向站点 URL")
    void rendersIndexDocWithLimit() {
        List<PluginInstallDocRenderer.InstallDocEntry> entries = List.of(
                new PluginInstallDocRenderer.InstallDocEntry("a", "1.0.0", "https://hub/plugins/t/a"),
                new PluginInstallDocRenderer.InstallDocEntry("b", "2.0.0", "https://hub/plugins/t/b"),
                new PluginInstallDocRenderer.InstallDocEntry("c", "3.0.0", "https://hub/plugins/t/c"));

        String markdown = renderer.renderIndex("示例站", "https://hub/plugins", entries, 2);

        assertThat(markdown).contains("`a@1.0.0`").contains("`b@2.0.0`");
        assertThat(markdown).doesNotContain("`c@3.0.0`");
        assertThat(markdown).contains("其余插件请在插件市场查看：https://hub/plugins");
        assertThat(CREDENTIALS.matcher(markdown).find()).isFalse();
    }
}
