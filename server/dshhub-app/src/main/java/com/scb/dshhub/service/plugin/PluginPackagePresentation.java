package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 包内展示默认值的唯一来源：预检与受理读同一份 README、用同一套截断。
 *
 * <p>预检页展示的概览必须与上架后详情页看到的是同一段文字，否则「预览时是空的、
 * 详情页却有内容」这种自相矛盾的观感就没有地方可以收敛。两项规则因此只写在这里：
 * <ol>
 *   <li><b>回落顺序</b>：门户覆盖值 → 包内 {@code dsh.overview} → 根目录 README 正文
 *       （{@link PluginMetadata#overview()} 已实现，本类不重排）；</li>
 *   <li><b>两段上限</b>：README 快照按 {@link PluginPackageInspector#MAX_README_CHARS} 截断，
 *       概览再按 {@link PluginMetadata#MAX_OVERVIEW_LENGTH} 截断——概览编辑器只接受后者，
 *       直接把 10 万字符的 README 透传进去，用户点开编辑器就撞校验。</li>
 * </ol>
 */
final class PluginPackagePresentation {

    private PluginPackagePresentation() {
    }

    /**
     * 包内正文（README 快照），与物化阶段写入版本行的那一份同源。
     *
     * @param entries 包内文件清单；来源（ZIP / Git / 重发）在此已无差别
     * @return 截断后的正文；包里没有 README 或内容只有空白时为 {@code null}
     */
    static String readme(List<PackageEntry> entries) {
        return PackageEntries.findReadme(entries)
                .map(file -> new String(file.content(), StandardCharsets.UTF_8))
                .filter(raw -> !raw.isBlank())
                .map(raw -> raw.length() <= PluginPackageInspector.MAX_README_CHARS
                        ? raw : raw.substring(0, PluginPackageInspector.MAX_README_CHARS))
                .orElse(null);
    }

    /**
     * 详细概览的包内默认值：显式声明优先，其次 README，并截到概览能接受的长度。
     *
     * @param metadata 已补上正文快照的元数据（{@link PluginMetadata#withBody(String)}）
     * @return 概览默认值；包内完全没有可展示正文时为 {@code null}
     */
    static String overview(PluginMetadata metadata) {
        String overview = metadata.overview();
        return overview != null && overview.length() > PluginMetadata.MAX_OVERVIEW_LENGTH
                ? overview.substring(0, PluginMetadata.MAX_OVERVIEW_LENGTH)
                : overview;
    }
}
