package com.scb.dshhub.dto;

import java.util.List;

/**
 * {@code GET /api/v1/reviews/{id}/plugin-detail} 的响应体。
 *
 * <p>与 {@link ReviewSkillDetailResponse} 同一个骨架，字段逐段对位：
 * {@code plugin}（身份与可见性）↔ {@code skill}、{@code version} ↔ {@code activeVersion}、
 * {@code presentation}（展示名 / 简介 / 概述 / 概述来源）、{@code documentationPath} +
 * {@code documentationContent}、{@code downloadUrl}、{@code visibilityChange}、{@code comparison}。
 * 三段展示、概述来源、变更对照、审批前置条件因此共用同一份契约定义（直接复用技能侧的嵌套记录，
 * OpenAPI 里是同一组 {@code $ref}），前端两个审核页共用同一个内容骨架，不再各写一套。
 *
 * <p>两处结构性差异是主体的，不是历史的：
 * <ol>
 *   <li>插件没有 {@code versions[]} / {@code avatarChange}：审核只受理一个版本快照，图标随版本提交、
 *       发布即生效，没有候选 / 申诉流；版本状态由 {@code versionStatus} 一个标量表达，
 *       与技能侧 {@code versions[].status} 同义。</li>
 *   <li>{@code build} 是插件独有的构建链证据：审核员要能核对「这份源码 ⇒ 那个产物」。
 *       技能包由作者直接上传，没有构建环节。</li>
 * </ol>
 *
 * <p>包内文件清单与技能侧 {@code files} 同位同名随详情一次下发：字段与 {@link SkillFileResponse}
 * 对齐，仅额外带一个 {@code binary} 区分二进制文件；审核页的内容区与技能侧一样直接读详情，
 * 不再单独请求清单。按单文件读取正文仍走 {@code /plugins/versions/{versionId}/files/content}。
 *
 * <p>展示三段与 {@code overviewSource} 的口径完全沿用 {@code PluginMetadata}：门户覆盖值
 * （{@code WEB}）→ 包内 {@code dsh.overview}（{@code PACKAGE}）→ 包根 README 快照（{@code README}），
 * 都没有时 {@code NONE}。审核员据此判断「这条概述是发布页填的还是包里带的」。
 *
 * @param plugin 插件身份与当前可见性；与技能侧 {@code skill} 同位
 * @param version 本次受理的版本号；与技能侧 {@code activeVersion} 同位
 * @param versionId 版本 id；包内文件端点按它寻址
 * @param versionStatus 版本状态（{@code PENDING_REVIEW} / {@code SCANNING} / {@code SCAN_FAILED} …）；
 *                      与技能侧 {@code versions[].status} 同义，页头摘要与前置禁用都用它
 * @param presentation 本次生效的展示内容（展示名 / 简介 / 概述 / 概述来源）
 * @param files 包内文件清单；与技能侧 {@code ReviewSkillDetailResponse.files} 同位同形（仅多一个 {@code binary}）
 * @param documentationPath 说明文档在包内的路径；没有正文时为 {@code null}
 * @param documentationContent 说明文档正文（README 快照）；没有正文时为 {@code null}
 * @param downloadUrl 本次审核版本的整包下载地址；与技能侧 {@code downloadUrl} 同形
 * @param visibilityChange 可见性变更单的扫描状态；普通版本审核为 {@code null}
 * @param build 构建链证据；非服务端构建的版本各字段为 {@code null}
 * @param comparison 跨版本对照（上一已上架版本 → 本次）；没有基线时为 {@code null}
 */
public record ReviewPluginDetailResponse(PluginProfile plugin,
                                         String version,
                                         Long versionId,
                                         String versionStatus,
                                         ReviewSkillDetailResponse.Presentation presentation,
                                         List<PluginFileResponse> files,
                                         String documentationPath,
                                         String documentationContent,
                                         String downloadUrl,
                                         ReviewSkillDetailResponse.VisibilityChange visibilityChange,
                                         Build build,
                                         ReviewSkillDetailResponse.Comparison comparison) {

    /**
     * 插件身份与可见性。
     *
     * @param id 插件 id
     * @param namespace 空间 slug
     * @param slug 插件 slug
     * @param packageName npm 包名
     * @param displayName 插件当前展示名（门户覆盖 → 包内 {@code dsh.displayName} → 包名）
     * @param summary 插件当前一句话简介；可为 {@code null}
     * @param visibility 插件当前可见范围（{@code PUBLIC} / {@code NAMESPACE_ONLY} / {@code PRIVATE}）
     * @param avatarUrl 图标绝对 URL；没有图标时为 {@code null}（前端用首字母占位）
     */
    public record PluginProfile(Long id,
                                String namespace,
                                String slug,
                                String packageName,
                                String displayName,
                                String summary,
                                String visibility,
                                String avatarUrl) {
    }

    /**
     * 构建链证据。
     *
     * @param sourceFingerprint 源码内容指纹（{@code sha256:} 前缀）；服务端构建过的版本才有
     * @param builderImageDigest 构建所用镜像 digest；部署侧未上报时为 {@code null}
     * @param packageManager 构建用的包管理器（{@code bun} / {@code npm}）；未构建为 {@code null}
     */
    public record Build(String sourceFingerprint,
                        String builderImageDigest,
                        String packageManager) {
    }
}
