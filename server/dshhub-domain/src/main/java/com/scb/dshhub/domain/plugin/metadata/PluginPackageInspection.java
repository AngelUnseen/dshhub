package com.scb.dshhub.domain.plugin.metadata;

import com.scb.dshhub.domain.plugin.PluginMarketContract;
import java.util.List;

/**
 * 包内 {@code package.json} 的同步解析结果（design §4.1 的 {@code PluginPackageInspection}）。
 *
 * @param packageName 规范化后的 npm 包名（可 scoped）
 * @param version 精确 SemVer（不接受 range / dist-tag）
 * @param enginesDsh 声明的 {@code engines.dsh} 约束，可空
 * @param readme 包根 README 快照，可空
 * @param iconPath {@code dsh.icon} / {@code icon} 声明的包内相对路径，未声明为 {@code null}
 */
public record PluginPackageInspection(String packageName,
                                      String version,
                                      String enginesDsh,
                                      String readme,
                                      String iconPath) {

    public PluginPackageInspection {
        if (packageName == null || packageName.isBlank()) {
            throw new IllegalArgumentException("packageName must not be blank");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("version must not be blank");
        }
    }

        /** 唯一的身份表述，用于唯一性判定与日志（不含任何凭据）。 */
    public String coordinate() {
        return packageName + "@" + version;
    }

    public boolean declaresIcon() {
        return iconPath != null && !iconPath.isBlank();
    }

    /** 图标校验结果：{@code valid=false} 时带稳定原因码，便于作者自修。 */
    public record IconValidation(boolean valid, String extension, String contentType,
                                 String reasonCode, String reason) {

        public static IconValidation ok(String extension, String contentType) {
            return new IconValidation(true, extension, contentType, null, null);
        }

        public static IconValidation invalid(String reasonCode, String reason) {
            return new IconValidation(false, null, null, reasonCode, reason);
        }

        /** 未声明图标：合法且无图标（索引省略 icon 键，不写占位）。 */
        public static IconValidation absent() {
            return new IconValidation(true, null, null, null, null);
        }
    }

    /** 合法的图标扩展名清单，与 {@link PluginMarketContract#ICON_EXTENSIONS} 同源。 */
    public static List<String> allowedIconExtensions() {
        return List.of("svg", "png", "jpg", "webp");
    }
}
