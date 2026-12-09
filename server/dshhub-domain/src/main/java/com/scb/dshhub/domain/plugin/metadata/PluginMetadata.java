package com.scb.dshhub.domain.plugin.metadata;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import java.util.Map;

/**
 * 插件包 {@code package.json} 的规范化元数据模型，字段与技能侧
 * {@code SkillMetadata} 逐一对应：{@code name} / {@code description} / {@code version} 同名同义，
 * {@code body} 对 {@code body}（包内正文），{@code frontmatter} 对 {@code frontmatter}
 * （原始键值全量保留），三个覆盖值与 {@code presentationInheritedFrom} 同名同义。
 *
 * <p>唯一的差异在取数位置：技能从 YAML 的 {@code metadata.*} 取展示字段，
 * 插件从 {@code package.json} 的 {@code dsh.*} 取（{@code dsh.displayName} /
 * {@code dsh.overview} / {@code dsh.icon} / {@code engines.dsh}），因此派生访问器直接读
 * {@link #frontmatter()}。
 *
 * <p>{@code enginesDsh} 与 {@code iconPath} 不单独成字段：它们是 {@code package.json} 的投影，
 * 用派生访问器表达，避免同一份数据在记录里存两处。
 *
 * <p>非空性由 {@link PluginMetadataParser} 在构造之前保证——{@code name} 与 {@code version}
 * 是受理与物化两条路径都必须校验的字段，记录本身不再重复判定。
 */
public record PluginMetadata(
        String name,
        String description,
        String version,
        String body,
        Map<String, Object> frontmatter,
        String displayNameOverride,
        String shortDescriptionOverride,
        String overviewOverride,
        String presentationInheritedFrom) {

    /** {@code plugin.display_name} 的列宽。 */
    public static final int MAX_DISPLAY_NAME_LENGTH = 200;

    /** 与技能侧 {@code short-description} 对齐：卡片只放一句话，超出即拒绝。 */
    public static final int MAX_SHORT_DESCRIPTION_LENGTH = 200;

    /** 与技能侧 {@code overview} 对齐。 */
    public static final int MAX_OVERVIEW_LENGTH = 20_000;

    /** {@code presentationInheritedFrom} 的取值：本次 override 由发布页输入产生，不是继承来的。 */
    public static final String PRESENTATION_SOURCE_PORTAL = "portal";

    /** 解析阶段的产物：三个覆盖值与继承来源尚未填写。 */
    public PluginMetadata(String name, String description, String version, String body,
                          Map<String, Object> frontmatter) {
        this(name, description, version, body, frontmatter, null, null, null, null);
    }

    /**
     * 补上包内正文（README）快照。
     *
     * <p>与技能侧读 {@code SKILL.md} 时一并取到正文不同，README 不在 {@code package.json} 里，
     * 只能在归档读取之后才能取到，因此物化阶段二次补齐，而不是解析阶段一次成型。
     */
    public PluginMetadata withBody(String body) {
        return new PluginMetadata(name, description, version, normalize(body), frontmatter,
                displayNameOverride, shortDescriptionOverride, overviewOverride, presentationInheritedFrom);
    }

    /** 显式门户输入会先校验，再成为版本快照的一部分。 */
    public PluginMetadata withDisplayNameOverride(String value) {
        String override = normalize(value);
        if (override != null && override.length() > MAX_DISPLAY_NAME_LENGTH) {
            throw new DomainBadRequestException("error.plugin.displayName.tooLong", MAX_DISPLAY_NAME_LENGTH);
        }
        return new PluginMetadata(name, description, version, body, frontmatter,
                override, shortDescriptionOverride, overviewOverride, presentationInheritedFrom);
    }

    public PluginMetadata withPresentation(String shortDescription, String overview, String inheritedFrom) {
        String shortValue = normalize(shortDescription);
        String overviewValue = normalize(overview);
        if (shortValue != null && shortValue.length() > MAX_SHORT_DESCRIPTION_LENGTH) {
            throw new DomainBadRequestException("error.plugin.shortDescription.tooLong", MAX_SHORT_DESCRIPTION_LENGTH);
        }
        if (overviewValue != null && overviewValue.length() > MAX_OVERVIEW_LENGTH) {
            throw new DomainBadRequestException("error.plugin.overview.tooLong", MAX_OVERVIEW_LENGTH);
        }
        return new PluginMetadata(name, description, version, body, frontmatter,
                displayNameOverride, shortValue, overviewValue, inheritedFrom);
    }

    /**
     * 包内是否自带了展示信息。
     *
     * <p>与技能侧 {@code SkillPublishService#hasPackagePresentation} 同规则：包自己声明了，
     * 就不该被上一版本的覆盖值盖掉；展示名不算在内——它是回落链的第一级，本身不参与继承判定。
     */
    public boolean declaresPresentation() {
        return packageOverview() != null;
    }

    /**
     * 新版本沿用上一已上架版本的展示覆盖值（版本继承）。
     *
     * <p>与技能侧 {@code SkillPublishService} 的继承分支同语义：门户填过的简介 / 概览属于"插件的形象"，
     * 不该因为作者发了一版新的 {@code package.json} 就退回包内描述；{@link #presentationInheritedFrom}
     * 记下来源版本，让"这条简介是谁留下的"在快照里可查。
     *
     * <p>三种情况原样返回本实例，调用方据返回值是否同一个对象决定要不要重写快照：
     * 包内已自带展示信息（{@link #declaresPresentation()}）、没有来源版本、来源版本没留过覆盖值。
     *
     * @param previous        上一已上架版本的元数据；{@code null} 表示没有可继承来源
     * @param previousVersion 来源版本号，写入 {@code presentationInheritedFrom}
     */
    public PluginMetadata inheritPresentationFrom(PluginMetadata previous, String previousVersion) {
        if (declaresPresentation() || previous == null
                || (previous.shortDescriptionOverride() == null && previous.overviewOverride() == null)) {
            return this;
        }
        return withPresentation(previous.shortDescriptionOverride(), previous.overviewOverride(),
                previousVersion);
    }

    /** 展示名：覆盖值优先，其次包内 {@code dsh.displayName}，最后回落包名（与卡片行为一致）。 */
    public String displayName() {
        if (displayNameOverride != null && !displayNameOverride.isBlank()
                && displayNameOverride.length() <= MAX_DISPLAY_NAME_LENGTH) {
            return displayNameOverride;
        }
        String declared = packageDisplayName();
        return declared != null && declared.length() <= MAX_DISPLAY_NAME_LENGTH ? declared : name;
    }

    /**
     * 一句话简介：覆盖值优先，其次包内 {@code description}；都没有时为 {@code null}。
     *
     * <p>与技能侧 {@code shortDescription()} 同构，少一层 {@code metadata.short-description}：
     * {@code package.json} 的 {@code description} 本身就是一句话，没有长短两套描述。
     */
    public String shortDescription() {
        return shortDescriptionOverride != null ? shortDescriptionOverride : description;
    }

    /** 详情概览：覆盖值优先，其次包内 {@code dsh.overview}，最后回落 README 快照。 */
    public String overview() {
        String packageOverview = packageOverview();
        return overviewOverride != null ? overviewOverride : (packageOverview != null ? packageOverview : body);
    }

    /** 包内显式概览；文档回退由 {@link #overview()} 负责。 */
    public String packageOverview() {
        return nestedText(frontmatter, "dsh", "overview");
    }

    /** 包内显式展示名；与技能侧 {@code metadata.display-name} 同角色。 */
    private String packageDisplayName() {
        String declared = nestedText(frontmatter, "dsh", "displayName");
        return declared != null ? declared : text(frontmatter, "displayName");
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
