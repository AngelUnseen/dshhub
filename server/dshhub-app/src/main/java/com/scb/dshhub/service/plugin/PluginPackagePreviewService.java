package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.validation.PluginBuildArtifactRule;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.dto.PluginPackagePreviewResponse;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 插件包预览：只读地给出「这个包是什么」，不建插件、不建版本、不写任何制品。
 *
 * <p>与技能侧 {@code SkillPackagePreviewService} 同角色：校验 → 失败即 400 → 回六个平铺字段。
 * 校验与发布共用同一个 {@link PluginPackageValidator}，因此「预览通过、发布才失败」只可能来自
 * 版本占用这类发布侧规则，不会来自包内容规则。
 *
 * <p>六项默认值里唯一需要读包内文件的是 {@code overview}：它与受理阶段共用
 * {@link PluginPackagePresentation} 的回落与截断规则（{@code dsh.overview} → README 正文），
 * 让「发布页看到的概览」与「上架后详情页看到的概览」是同一段文字。技能侧这一步放在浏览器里做
 * （解压读 {@code SKILL.md}），插件侧只能放在服务端：Git 来源的包在浏览器里根本拿不到。
 *
 * <p>预览与发布共用同一条「必须是构建产物」的闸门（{@link PluginBuildArtifactRule}）：
 * 让作者在选完包的那一刻就知道要回本地构建，而不是填完整个表单、点了发布才被拒。
 */
@Service
public class PluginPackagePreviewService {

    private final PluginPackageValidator validator;

    public PluginPackagePreviewService(PluginPackageValidator validator) {
        this.validator = validator;
    }

    /**
     * 预览一个已经取出的包。
     *
     * <p>顺序与发布逐条对齐：结构+清单校验 → 必须是构建产物 → 完整内容校验。
     * 平台只收构建产物，因此这里没有「要不要构建」的判定，响应里的
     * {@code buildRequired} 恒为 {@code false}（字段保留是为了不改动已生成的接口类型）。
     */
    public PluginPackagePreviewResponse preview(List<PackageEntry> entries) {
        // 清单只解析一次：校验把它带回来，不必为了六个字段再读一遍同一份字节。
        PluginMetadata metadata = validator.requireValid(entries, false);
        PluginBuildArtifactRule.requireBuiltArtifact(entries, metadata, validator);
        validator.requireValid(entries, metadata, true);
        // README 不在 package.json 里，只能在归档读出来之后补进正文快照，与物化阶段同一条路径。
        PluginMetadata complete = metadata.withBody(PluginPackagePresentation.readme(entries));
        return new PluginPackagePreviewResponse(metadata.name(),
                metadata.displayName(),
                metadata.description(),
                metadata.shortDescription(),
                PluginPackagePresentation.overview(complete),
                metadata.version(),
                false);
    }
}
