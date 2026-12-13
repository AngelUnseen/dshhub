package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.build.PackageOrigin;
import com.scb.dshhub.domain.plugin.build.PluginBuildDecision;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.validation.PluginPackageValidator;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.dto.PluginPackagePreviewResponse;
import java.util.List;
import java.util.Map;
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
 */
@Service
public class PluginPackagePreviewService {

    private final PluginPackageValidator validator;

    public PluginPackagePreviewService(PluginPackageValidator validator) {
        this.validator = validator;
    }

    /**
     * 预览一个已经取出的包（不带构建信息，等价于「服务端构建未开启」）。
     *
     * @param entries 包内文件清单；来源（ZIP / Git）在此已无差别
     * @throws DomainBadRequestException 包内容不合规，或缺少可解析的 {@code package.json}
     */
    public PluginPackagePreviewResponse preview(List<PackageEntry> entries) {
        return preview(entries, false);
    }

    /**
     * 预览一个已经取出的包，并给出「发布时是否需要服务端构建」的判定。
     *
     * <p>三点与发布链路逐条对齐：
     *
     * <ol>
     *   <li><b>入口缺失不是预览错误</b>：源码树本来就没有 {@code lib/index.js}，构建会产出它。
     *       这里跳过入口检查，让作者在填表之前就能看到包名与版本；</li>
     *   <li><b>「构建不出来」才 400</b>：缺入口又没有 build 脚本、或者构建开关关着，
     *       发布时同样会被拒。预览提前用同一句文案告诉作者，比等到提交后才报错好；</li>
     *   <li><b>要构建就明说</b>：响应带 {@code buildRequired}，页面据此提示「将使用服务端构建」，
     *       作者不会以为上传的字节会被原样分发。</li>
     * </ol>
     *
     * @param buildEnabled 服务端构建开关；与发布接口取同一个 bean
     */
    public PluginPackagePreviewResponse preview(List<PackageEntry> entries, boolean buildEnabled) {
        // 清单只解析一次：校验把它带回来，不必为了六个字段再读一遍同一份字节。
        PluginMetadata metadata = validator.requireValid(entries, false);
        PluginBuildDecision decision = PluginBuildDecision.decide(PackageOrigin.UPLOAD, entries,
                metadata, buildEnabled, validator);
        if (decision.isUnbuildable()) {
            throw buildRequired(decision);
        }
        // README 不在 package.json 里，只能在归档读出来之后补进正文快照，与物化阶段同一条路径。
        PluginMetadata complete = metadata.withBody(PluginPackagePresentation.readme(entries));
        return new PluginPackagePreviewResponse(metadata.name(),
                metadata.displayName(),
                metadata.description(),
                metadata.shortDescription(),
                PluginPackagePresentation.overview(complete),
                metadata.version(),
                decision.requiresBuild());
    }

    /** 「发布时也一定过不去」的那几种情形：文案直接借用发布接口，作者不必读两套说法。 */
    private static DomainBadRequestException buildRequired(PluginBuildDecision decision) {
        String detail = switch (decision.reason()) {
            case BUILD_DISABLED -> "server-side build is disabled on this deployment";
            case UNBUILDABLE_ENTRY_MISSING -> (decision.entryPath() == null ? "an entry file"
                    : decision.entryPath() + " (declared by " + decision.declaredBy() + ")")
                    + " is missing and package.json has no build script to produce it";
            default -> "the package cannot be built";
        };
        return new DomainBadRequestException("error.plugin.publish.buildRequired",
                "PLUGIN_PACKAGE_BUILD_REQUIRED", Map.of("reason", detail));
    }
}
