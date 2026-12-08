package com.scb.dshhub.domain.plugin.preview;

import java.util.List;

/**
 * 预检产出物，序列化后存进 {@code plugin_preview.metadata_json}。
 *
 * <p>受理阶段要用它做两件事：给 202 响应回填统计，以及核对
 * {@code confirmWarnings}——用户确认过的提示必须覆盖这里的 {@link #warnings()}。
 * 不存的话，publish 既说不出「这个包有 3 万条目」，也无法判断用户是否真的确认过。
 *
 * @param entryCount         包内条目数
 * @param uncompressedBytes  解压后总体积
 * @param warnings           需要用户确认的提示码，顺序即展示顺序
 * @param repositoryUrl      git 来源的<b>规范化</b>仓库地址（已去凭据）；zip 来源为 {@code null}
 */
public record PluginPreviewMetadata(int entryCount, long uncompressedBytes, List<String> warnings,
                                    String repositoryUrl) {

    public PluginPreviewMetadata {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
