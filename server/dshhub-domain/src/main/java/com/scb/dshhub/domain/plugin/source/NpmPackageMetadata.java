package com.scb.dshhub.domain.plugin.source;

import java.util.List;
import java.util.Map;

/**
 * 服务端看到的 npm registry 元数据。
 *
 * @param packageName 规范化的包名
 * @param version 提交时解析并冻结的非预发布版本
 * @param distTags registry 的 dist-tags
 * @param tarballUrl 可匿名读取的 tarball 地址
 * @param shasum registry 提供的完整性值
 * @param engines 声明的 engine 约束
 */
public record NpmPackageMetadata(String packageName,
                                 String version,
                                 Map<String, String> distTags,
                                 String tarballUrl,
                                 String shasum,
                                 Map<String, String> engines,
                                 List<String> dependencies) {
}
