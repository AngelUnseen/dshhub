package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.plugin.metadata.PluginIconValidation;
import com.scb.dshhub.domain.plugin.metadata.PluginMetadata;
import com.scb.dshhub.domain.plugin.validation.PluginPackageInspector;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.validation.PackageEntries;
import com.scb.dshhub.domain.shared.validation.PackageEntry;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 图标预检：两条来源共用同一份「声明 → 定位 → 校验」的规则。
 *
 * <p>规则本身（魔数、32 KiB 上限、SVG 禁止脚本/事件/外链）在
 * {@link PluginPackageInspector}，这里只负责归档线性的部分——按声明路径找文件、
 * 找不到时回落到包根同名文件——因此不能放进 domain：定位依赖 infra 的归档抽象。
 *
 * <p>ZIP 与 Git 必须走同一条判定：此前只有 Git 侧做图标校验，同一个包换个入口
 * 就会得到不同结论。
 */
@Component
public class PluginIconPrecheck {

    private final PluginPackageInspector inspector;

    public PluginIconPrecheck(PluginPackageInspector inspector) {
        this.inspector = Objects.requireNonNull(inspector);
    }

    /**
     * 声明了图标就必须合格；未声明则直接放行。
     *
     * @param entries  已通过安全解包的包内文件清单
     * @param metadata 由包根 {@code package.json} 解析出的元数据
     * @throws DomainBadRequestException 声明了图标但缺失、超限或类型/SVG 规则不通过
     */
    public void requireValid(List<PackageEntry> entries, PluginMetadata metadata) {
        if (!metadata.declaresIcon()) {
            return;
        }
        String declared = metadata.iconPath().replaceAll("^\\./+", "");
        Optional<PackageEntry> iconFile = PackageEntries.find(entries, declared);
        if (iconFile.isEmpty() && declared.indexOf('/') >= 0) {
            iconFile = PackageEntries.findRootFile(entries, declared.substring(declared.lastIndexOf('/') + 1));
        }
        PluginIconValidation icon = inspector.validateIcon(
                iconFile.map(PackageEntry::content).orElse(null));
        if (!icon.valid()) {
            throw new DomainBadRequestException("plugin.error.iconInvalid",
                    PluginPackageInspector.ICON_INVALID,
                    details("reason", icon.reason(),
                            "actualType", icon.extension(),
                            "limitBytes", PluginPackageInspector.MAX_ICON_BYTES));
        }
    }

    /** {@code Map.of} 不接受 null 值，原因/类型缺失时统一落空串。 */
    private static Map<String, Object> details(Object... pairs) {
        Map<String, Object> detail = new LinkedHashMap<>();
        for (int index = 0; index < pairs.length; index += 2) {
            detail.put(String.valueOf(pairs[index]), pairs[index + 1] == null ? "" : pairs[index + 1]);
        }
        return detail;
    }
}
