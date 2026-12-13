package com.scb.dshhub.dto;

/**
 * 包内默认值预览；预览不会创建插件，也不会改动任何文件。
 *
 * @param buildRequired 发布这个包时是否需要服务端构建。{@code true} 表示上传的是源码树，
 *                      最终分发的是构建产物而不是这些字节——发布页必须把这件事说出来，
 *                      否则作者会以为上传的文件会原样上架
 */
public record PluginPackagePreviewResponse(String name,
                                           String displayName,
                                           String description,
                                           String shortDescription,
                                           String overview,
                                           String version,
                                           boolean buildRequired) {

    /** 已知不需要构建的旧形态（预览降级路径与测试夹具用）。 */
    public PluginPackagePreviewResponse(String name, String displayName, String description,
                                        String shortDescription, String overview, String version) {
        this(name, displayName, description, shortDescription, overview, version, false);
    }
}
