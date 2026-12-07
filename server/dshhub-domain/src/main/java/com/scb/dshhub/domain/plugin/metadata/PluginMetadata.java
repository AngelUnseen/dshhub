package com.scb.dshhub.domain.plugin.metadata;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.util.Map;

/**
 * 插件包 {@code package.json} 的规范化元数据模型，字段与技能侧
 * {@code SkillMetadata} 逐一对应：{@code name} / {@code description} / {@code version} 同名同义，
 * {@code body} 对 {@code body}（包内正文），{@code frontmatter} 对 {@code frontmatter}
 * （原始键值全量保留），三个覆盖值与 {@code presentationInheritedFrom} 同名同义。
 *
 * <p>唯一的差异在读取位置：技能从 YAML 的 {@code metadata.*} 取展示字段，
 * 插件从 {@code package.json} 的平铺键取（{@code displayName} / {@code description} /
 * {@code dsh.icon} / {@code engines.dsh}），因此派生访问器直接读 {@link #frontmatter()}。
 *
 * <p>{@code enginesDsh} 与 {@code iconPath} 不单独成字段：它们是 {@code package.json} 的投影，
 * 用派生访问器表达，避免同一份数据在记录里存两处。
 *
 * <p>非空性由 {@code PluginPackageInspector} 在构造之前保证——{@code name} 与 {@code version}
 * 是受理与物化两条路径都必须校验的字段，记录本身不再重复判定，以便历史快照可以容错反序列化。
 */
public record PluginMetadata(
        String name,
        String description,
        String version,
        String body,
        Map<String, Object> frontmatter,
        String displayNameOverride,
        String summaryOverride,
        String overviewOverride,
        String presentationInheritedFrom) {

    /** {@code plugin.display_name} 的列宽。 */
    public static final int MAX_DISPLAY_NAME_LENGTH = 200;

    /** 与技能侧 {@code short-description} 对齐：卡片只放一句话，超出即拒绝。 */
    public static final int MAX_SUMMARY_LENGTH = 200;

    /** 与技能侧 {@code overview} 对齐。 */
    public static final int MAX_OVERVIEW_LENGTH = 20_000;

    /** 解析阶段的产物：三个覆盖值与继承来源尚未填写。 */
    public PluginMetadata(String name, String description, String version, String readme,
                          Map<String, Object> packageJson) {
        this(name, description, version, readme, packageJson, null, null, null, null);
    }

    /**
     * 补上 README 快照。
     *
     * <p>与技能侧 {@code body} 不同，README 不在 {@code package.json} 里，只能在归档读取之后
     * 才能取到，因此物化阶段二次补齐，而不是解析阶段一次成型。
     */
    public PluginMetadata withReadme(String body) {
        return new PluginMetadata(name, description, version, body, frontmatter,
                displayNameOverride, summaryOverride, overviewOverride, presentationInheritedFrom);
    }

    /** 显式门户输入会先校验，再成为版本快照的一部分。 */
    public PluginMetadata withDisplayNameOverride(String body) {
        String override = normalize(body);
        if (override != null && override.length() > MAX_DISPLAY_NAME_LENGTH) {
            throw new DomainBadRequestException("error.plugin.displayName.tooLong", MAX_DISPLAY_NAME_LENGTH);
        }
        return new PluginMetadata(name, description, version, this.body, frontmatter,
                override, summaryOverride, overviewOverride, presentationInheritedFrom);
    }

    public PluginMetadata withPresentation(String summary, String overview, String inheritedFrom) {
        String summaryValue = normalize(summary);
        String overviewValue = normalize(overview);
        if (summaryValue != null && summaryValue.length() > MAX_SUMMARY_LENGTH) {
            throw new DomainBadRequestException("error.plugin.summary.tooLong", MAX_SUMMARY_LENGTH);
        }
        if (overviewValue != null && overviewValue.length() > MAX_OVERVIEW_LENGTH) {
            throw new DomainBadRequestException("error.plugin.overview.tooLong", MAX_OVERVIEW_LENGTH);
        }
        return new PluginMetadata(name, description, version, body, frontmatter,
                displayNameOverride, summaryValue, overviewValue, inheritedFrom);
    }

    /** 展示名：覆盖值优先，其次包内 {@code displayName}，最后回落包名（与卡片行为一致）。 */
    public String displayName() {
        if (displayNameOverride != null && !displayNameOverride.isBlank()
                && displayNameOverride.length() <= MAX_DISPLAY_NAME_LENGTH) {
            return displayNameOverride;
        }
        String declared = text(frontmatter, "displayName");
        return declared != null && declared.length() <= MAX_DISPLAY_NAME_LENGTH ? declared : name;
    }

    /** 一句话简介：覆盖值优先，其次包内 {@code description}；都没有时为 {@code null}。 */
    public String summary() {
        return summaryOverride != null ? summaryOverride : description;
    }

    /** 详情概览：覆盖值优先，否则回落 README 快照。 */
    public String overview() {
        return overviewOverride != null ? overviewOverride : body;
    }

    /** {@code engines.dsh} 的投影；未声明为 {@code null}。 */
    public String enginesDsh() {
        return nestedText(frontmatter, "engines", "dsh");
    }

    /** 图标声明：{@code dsh.icon} 优先，回落根级 {@code icon}。 */
    public String iconPath() {
        String declared = nestedText(frontmatter, "dsh", "icon");
        return declared != null ? declared : text(frontmatter, "icon");
    }

    public boolean declaresIcon() {
        return iconPath() != null;
    }

    /** 唯一的身份表述，用于唯一性判定与日志（不含任何凭据）。 */
    public String coordinate() {
        return name + "@" + version;
    }

    private static String normalize(String value) {
        return value == null || value.strip().isEmpty() ? null : value.strip();
    }

    private static String text(Map<String, Object> values, String key) {
        if (values == null || !(values.get(key) instanceof String value)) {
            return null;
        }
        return normalize(value);
    }

    private static String nestedText(Map<String, Object> values, String objectKey, String key) {
        if (values == null || !(values.get(objectKey) instanceof Map<?, ?> nested)) {
            return null;
        }
        return nested.get(key) instanceof String value ? normalize(value) : null;
    }
}
