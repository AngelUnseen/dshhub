package com.scb.dshhub.domain.plugin.index;

/**
 * 安装文档的**固定模板**（{@code PRD §5.3} 的 7 段，顺序不可调）。
 *
 * <p>段名集中在这里，渲染器与测试都引用常量：段序调整过一次（6 段 → 7 段），
 * 若把标题散落在字符串里，下一次调整必然漏一处。按段名对应的取值规则见 design §4.5。
 *
 * <p>三条硬约束（违反即缺陷）：
 * <ol>
 *   <li>命令固定 {@code dsh plugin --profile <profile> add {name}@{version} --ignore-scripts}；</li>
 *   <li>全文<b>不含</b>任何 Token / 账密 / registry 凭据；</li>
 *   <li>全文<b>不含</b>能力摘要 / 风险摘要 / 裁决徽标（用户侧本期不展示披露）。</li>
 * </ol>
 */
public final class PluginInstallDocTemplate {

    /** ① 标题 + 一句话。 */
    public static final String SECTION_TITLE = "安装 DSH 插件";

    /** ② 需要安装的内容。 */
    public static final String SECTION_REQUIREMENTS = "需要安装的内容";

    /** ③ 安装步骤。 */
    public static final String SECTION_STEPS = "安装步骤";

    /** ④ 校验。 */
    public static final String SECTION_VERIFY = "校验";

    /** ⑤ 卸载。 */
    public static final String SECTION_UNINSTALL = "卸载";

    /** ⑥ 提示。 */
    public static final String SECTION_NOTICES = "提示";

    /** ⑦ 取不到包时。 */
    public static final String SECTION_TROUBLESHOOTING = "取不到包时";

    /** 7 段标题的固定顺序，供一致性测试逐项断言。 */
    public static final java.util.List<String> SECTION_ORDER = java.util.List.of(
            SECTION_TITLE,
            SECTION_REQUIREMENTS,
            SECTION_STEPS,
            SECTION_VERIFY,
            SECTION_UNINSTALL,
            SECTION_NOTICES,
            SECTION_TROUBLESHOOTING);

    /** 安装命令模板；版本段必须与路径里的 {@code {version}} 逐字符一致。 */
    public static final String COMMAND_TEMPLATE =
            "dsh plugin --profile <profile> add %s@%s --ignore-scripts";

    /** 卸载命令模板。 */
    public static final String UNINSTALL_TEMPLATE = "dsh plugin --profile <profile> remove %s";

    /** 列表命令（校验段用）。 */
    public static final String LIST_COMMAND = "dsh plugin --profile <profile> list";

    private PluginInstallDocTemplate() {
    }

    /** 渲染命令；包名与版本由同一个 {@code version} 变量提供，避免"复制哪个版本就装哪个版本"失效。 */
    public static String command(String packageName, String version) {
        return String.format(COMMAND_TEMPLATE, packageName, version);
    }

    /** Render a pinned Git target for direct installation outside the index. */
    public static String gitCommand(String repositoryUrl, String commit) {
        // Commands are copied into a shell. Only render canonical URLs with shell-safe characters.
        if (!repositoryUrl.matches("(?:https?://|ssh://)[A-Za-z0-9._~:/@\\[\\]-]+")
                || !commit.matches("[0-9a-fA-F]{40}")) {
            return null;
        }
        return "dsh plugin --profile <profile> add \"git+" + repositoryUrl + "#" + commit
                + "\" --ignore-scripts";
    }
}
