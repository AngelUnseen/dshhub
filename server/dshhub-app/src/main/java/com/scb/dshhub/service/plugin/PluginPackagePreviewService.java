package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadataParser;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import com.scb.dshhub.domain.shared.validation.ValidationResult;
import com.scb.dshhub.dto.PluginPackagePreviewResponse;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 插件包预览：只读地给出「这个包是什么」，不建插件、不建版本、不写任何制品。
 *
 * <p>与技能侧 {@code SkillPackagePreviewService} 逐行同构：校验 → 失败即 400 → 取清单 →
 * 解析元数据 → 回六个平铺字段。校验与发布共用同一个
 * {@link PluginPackageValidator}，因此「预览通过、发布才失败」只可能来自版本占用这类
 * 发布侧规则，不会来自包内容规则。
 */
@Service
public class PluginPackagePreviewService {

    private static final String PACKAGE_JSON = "package.json";

    private final PluginPackageValidator validator;
    private final PluginMetadataParser parser;

    public PluginPackagePreviewService(PluginPackageValidator validator, PluginMetadataParser parser) {
        this.validator = validator;
        this.parser = parser;
    }

    /**
     * 预览一个已经取出的包。
     *
     * @param entries 包内文件清单；来源（ZIP / Git）在此已无差别
     * @throws DomainBadRequestException 包内容不合规，或缺少可解析的 {@code package.json}
     */
    public PluginPackagePreviewResponse preview(List<PackageEntry> entries) {
        ValidationResult validation = validator.validate(entries);
        if (!validation.passed()) {
            throw new DomainBadRequestException("error.plugin.publish.package.invalid",
                    String.join(", ", validation.errors()));
        }
        PackageEntry packageJson = PackageEntries.findRootFile(entries, PACKAGE_JSON)
                .orElseThrow(() -> new DomainBadRequestException(
                        PluginMetadataParser.PACKAGE_JSON_MISSING));
        PluginMetadata metadata = parser.parse(packageJson.content());
        return new PluginPackagePreviewResponse(metadata.name(),
                metadata.displayName(),
                metadata.description(),
                metadata.shortDescription(),
                metadata.packageOverview(),
                metadata.version());
    }
}
