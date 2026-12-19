package com.scb.dshhub.domain.plugin.index;

import java.util.Objects;

/**
 * 索引 {@code plugins[].versions[]} 的一项（design §8.1）。
 *
 * <p>白名单字段集：只有 {@code version} / {@code publishTimestamp} / {@code engines} / {@code source}
 * 会被 writer 写出，因此上传方式（{@code submission_source}）在结构上就进不了索引（§8.4 第 17 条）。
 *
 * @param version 精确 SemVer
 * @param publishTimestamp 上架时间（Unix 秒）；由 {@code plugin_version.published_at}（TIMESTAMPTZ）折算而来
 * @param enginesDsh 声明的 DSH 版本约束；{@code null} 时 {@code engines} 整键省略
 * @param source 分发来源判定结果
 */
public record DshIndexVersion(String version, Long publishTimestamp, String enginesDsh, DshIndexSource source) {

    public DshIndexVersion {
        Objects.requireNonNull(version, "version must not be null");
        Objects.requireNonNull(source, "source must not be null");
    }
}
