package com.scb.dshhub.domain.plugin.index;

import java.util.List;
import java.util.Objects;

/**
 * 安装文档的纯渲染器（design §4.5、{@code PRD §5.3}）。
 *
 * <p>实时渲染、不物化：物化会引入第二份需要重建的产物，重建失败时会出现
 * "索引指向 A 版本、文档说 B 版本"的不一致。渲染必须无 I/O、无时钟、无随机，
 * 同一 {@code (slug, version)} 的内容恒定，才能放心给 {@code max-age=60}。
 *
 * <p>7 段顺序见 {@link PluginInstallDocTemplate#SECTION_ORDER}；本类只拼字符串，
 * 不判断可见性、不判版本状态——那是 {@code PluginQueryService} 的职责（唯一判定入口）。
 */
public final class PluginInstallDocRenderer {

    /**
     * 文档内容：全部字段由调用方（查询服务）决定，渲染器不回落、不猜测。
     *
     * @param siteName 站点名
     * @param namespaceSlug 空间 slug
     * @param pluginSlug 插件 slug
     * @param packageName npm 包名
     * @param version 精确版本（与路径段一致）
     * @param enginesDsh 声明的 DSH 版本约束；可为 {@code null}
     * @param source 分发来源判定结果（只用于"来源"一行）
     * @param installDocUrl 本文档自身的绝对 URL
     * @param detailUrl 详情页绝对 URL
     */
    public record InstallDoc(String siteName,
                             String namespaceSlug,
                             String pluginSlug,
                             String packageName,
                             String version,
                             String enginesDsh,
                             DshIndexSource source,
                             String installDocUrl,
                             String detailUrl) {

        public InstallDoc {
            Objects.requireNonNull(packageName, "packageName must not be null");
            Objects.requireNonNull(version, "version must not be null");
            Objects.requireNonNull(source, "source must not be null");
            Objects.requireNonNull(namespaceSlug, "namespaceSlug must not be null");
            Objects.requireNonNull(pluginSlug, "pluginSlug must not be null");
        }
    }

    /** 索引文档里的一行插件（{@code /dsh/install/index.md} 只列前 50 个）。 */
    public record InstallDocEntry(String packageName, String version, String detailUrl) {

        public InstallDocEntry {
            Objects.requireNonNull(packageName, "packageName must not be null");
            Objects.requireNonNull(version, "version must not be null");
        }
    }

    /** 单个插件的安装文档（7 段）。 */
    public String render(InstallDoc doc) {
        Objects.requireNonNull(doc, "doc must not be null");
        String site = hasText(doc.siteName()) ? doc.siteName().trim() : "DSHHub";
        StringBuilder out = new StringBuilder(1024);

        // ① 标题 + 一句话
        out.append("# ").append(PluginInstallDocTemplate.SECTION_TITLE).append(' ')
                .append(doc.packageName()).append('\n').append('\n');
        out.append(site).append(" 插件市场中的 `").append(doc.packageName())
                .append("` 已上架，本页给出安装版本 `").append(doc.version()).append("` 的完整步骤。\n\n");

        // ② 需要安装的内容
        out.append("## ").append(PluginInstallDocTemplate.SECTION_REQUIREMENTS).append('\n').append('\n');
        out.append("- 插件：`").append(doc.packageName()).append('@').append(doc.version()).append("`\n");
        if (hasText(doc.enginesDsh())) {
            out.append("- 适用 DSH 版本：`").append(doc.enginesDsh().trim()).append("`\n");
        }
        out.append("- 来源：").append(sourceLine(doc.source())).append('\n');
        out.append('\n');

        // ③ 安装步骤
        out.append("## ").append(PluginInstallDocTemplate.SECTION_STEPS).append('\n').append('\n');
        out.append("```bash\n")
                .append(PluginInstallDocTemplate.command(doc.packageName(), doc.version()))
                .append("\n```\n\n");
        out.append("命令中的版本与本页路径中的版本一致，复制哪一份就安装哪一份。\n\n");

        // ④ 校验
        out.append("## ").append(PluginInstallDocTemplate.SECTION_VERIFY).append('\n').append('\n');
        out.append("```bash\n").append(PluginInstallDocTemplate.LIST_COMMAND).append("\n```\n\n");
        out.append("列表中出现 `").append(doc.packageName()).append('@').append(doc.version())
                .append("` 即表示安装完成。\n\n");

        // ⑤ 卸载
        out.append("## ").append(PluginInstallDocTemplate.SECTION_UNINSTALL).append('\n').append('\n');
        out.append("```bash\n")
                .append(String.format(PluginInstallDocTemplate.UNINSTALL_TEMPLATE, doc.packageName()))
                .append("\n```\n\n");

        // ⑥ 提示
        out.append("## ").append(PluginInstallDocTemplate.SECTION_NOTICES).append('\n').append('\n');
        out.append("- 安装过程不执行包内的安装脚本，加 `--ignore-scripts` 是刻意为之。\n");
        out.append("- 本页内容与插件市场索引同源；索引更新后本页可能短暂保留上一版本说明，以索引为准。\n");
        if (hasText(doc.detailUrl())) {
            out.append("- 详情页：").append(doc.detailUrl()).append('\n');
        }
        out.append('\n');

        // ⑦ 取不到包时
        out.append("## ").append(PluginInstallDocTemplate.SECTION_TROUBLESHOOTING).append('\n').append('\n');
        // PRD §5.3 ⑦ 的固定句：逐字写死。用户遇到 "EACCES / 401" 时的第一反应就是去配 token，
        // 而这期**不允许**也**不需要**任何凭据——不写这句，文档等于把人引到死路上。
        out.append("- 本站的包分发地址已开放匿名只读，无需配置凭据；若报权限错误请联系管理员。\n");
        out.append("- 确认本页路径中的版本仍为 `").append(doc.version())
                .append("`；撤下的版本会返回 404 而不是改指其他版本。\n");
        out.append("- 确认 DSH 版本满足「需要安装的内容」中的约束。\n");
        out.append("- 若仍失败，请把本页地址与命令回显反馈给站点管理员。\n");

        return out.toString();
    }

    /**
     * {@code /dsh/install/index.md}：全站安装索引。
     *
     * <p>只列前 {@code limit} 个插件（design §4.5「列出前 50 个，超出指向站点 URL」），
     * 避免文档本身随索引线性膨胀。
     */
    public String renderIndex(String siteName, String marketUrl, List<InstallDocEntry> entries, int limit) {
        String site = hasText(siteName) ? siteName.trim() : "DSHHub";
        List<InstallDocEntry> safe = entries == null ? List.of() : entries;
        int effectiveLimit = limit <= 0 ? safe.size() : Math.min(limit, safe.size());
        StringBuilder out = new StringBuilder(1024);
        out.append("# ").append(PluginInstallDocTemplate.SECTION_TITLE).append('\n').append('\n');
        out.append(site).append(" 插件市场提供 DSH 插件索引与逐插件安装文档。\n\n");
        out.append("## ").append(PluginInstallDocTemplate.SECTION_STEPS).append('\n').append('\n');
        out.append("先按插件名在下方清单中找到条目，再打开它的安装页复制命令。\n\n");
        for (int i = 0; i < effectiveLimit; i++) {
            InstallDocEntry entry = safe.get(i);
            out.append("- `").append(entry.packageName()).append('@').append(entry.version()).append('`');
            if (hasText(entry.detailUrl())) {
                out.append(" — ").append(entry.detailUrl());
            }
            out.append('\n');
        }
        if (safe.size() > effectiveLimit) {
            out.append('\n').append("其余插件请在插件市场查看：").append(marketUrl).append('\n');
        }
        out.append('\n');
        out.append("## ").append(PluginInstallDocTemplate.SECTION_TROUBLESHOOTING).append('\n').append('\n');
        out.append("- 清单为空表示当前没有已上架的插件，或索引尚未生成。\n");
        if (hasText(marketUrl)) {
            out.append("- 站点入口：").append(marketUrl).append('\n');
        }
        return out.toString();
    }

    /** 来源一行：npm 只写"npm 软件包"，git 写仓库地址 + 提交号（不写内部主机名之外的信息）。 */
    private String sourceLine(DshIndexSource source) {
        if (source.isNpm()) {
            return "npm 软件包";
        }
        StringBuilder line = new StringBuilder("Git 仓库 ");
        line.append(hasText(source.url()) ? source.url() : "（地址缺失）");
        if (hasText(source.commit())) {
            line.append("（提交 ").append(source.commit()).append("）");
        }
        return line.toString();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
