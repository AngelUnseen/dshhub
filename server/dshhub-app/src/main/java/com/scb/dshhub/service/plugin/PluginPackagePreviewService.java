package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.dto.PluginPackagePreviewResponse;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 插件包预览：只读地给出「这个包是什么」，不建插件、不建版本、不写任何制品。
 *
 * <p>与技能侧 {@code SkillPackagePreviewService} 同角色：校验 → 失败即 400 → 回六个平铺字段。
 * 校验与发布共用同一个 {@link PluginPackageValidator#requireValid(List)}，因此「预览通过、
 * 发布才失败」只可能来自版本占用这类发布侧规则，不会来自包内容规则。
 *
 * <p>六项默认值里唯一需要读包内文件的是 {@code overview}：它与受理阶段共用
 * {@link PluginPackagePresentation} 的回落与截断规则（{@code dsh.overview} → README 正文），
 * 让「发布页看到的概览」与「上架后详情页看到的概览」是同一段文字。技能侧这一步放在浏览器里做
 * （解压读 {@code SKILL.md}），插件侧只能放在服务端：Git 来源的包在浏览器里根本拿不到。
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
     * <p>校验走 {@link PluginPackageValidator#requireValid(List)}：受理、物化、重发用的都是
     * 同一个入口，预览不再自己写一遍「校验 + 抛 400」，否则四处的文案迟早会各改各的。
     * 清单也只解析一次——校验把它带回来，不必为了六个字段再读一遍同一份字节。
     *
     * @param entries 包内文件清单；来源（ZIP / Git）在此已无差别
     * @throws DomainBadRequestException 包内容不合规，或缺少可解析的 {@code package.json}
     */
    public PluginPackagePreviewResponse preview(List<PackageEntry> entries) {
        PluginMetadata metadata = validator.requireValid(entries);
        // README 不在 package.json 里，只能在归档读出来之后补进正文快照，与物化阶段同一条路径。
        PluginMetadata complete = metadata.withBody(PluginPackagePresentation.readme(entries));
        return new PluginPackagePreviewResponse(metadata.name(),
                metadata.displayName(),
                metadata.description(),
                metadata.shortDescription(),
                PluginPackagePresentation.overview(complete),
                metadata.version());
    }
}
