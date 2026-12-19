package com.scb.dshhub.domain.skill;

import com.scb.dshhub.domain.shared.PackageContentFingerprint;
import java.util.List;

/**
 * 技能侧的内容标识入口。
 *
 * <p>算法已上移到 {@link PackageContentFingerprint}：插件侧构建后也要用同一口径回答
 * 「内容变没变」，两处各写一份必然在排序或分隔符上漂移。这里保留同名入口，是因为
 * 安装计划、版本解析与既有调用方都以 {@code SkillFingerprint} 表达语义。
 */
public final class SkillFingerprint {

    private SkillFingerprint() {
    }

    /** 与 {@link PackageContentFingerprint.FileHash} 同形；保留别名避免大范围改签名。 */
    public record FileHash(String path, String sha256) {
    }

    public static String compute(List<FileHash> files) {
        if (files == null) {
            throw new IllegalArgumentException("files must not be null");
        }
        return PackageContentFingerprint.compute(files.stream()
                .map(file -> new PackageContentFingerprint.FileHash(file.path(), file.sha256()))
                .toList());
    }
}
