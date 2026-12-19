package com.scb.dshhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record ReviewSkillDetailResponse(
        SkillDetailResponse skill,
        List<SkillVersionResponse> versions,
        List<SkillFileResponse> files,
        String documentationPath,
        String documentationContent,
        String downloadUrl,
        String activeVersion,
        AvatarChange avatarChange,
        VisibilityChange visibilityChange,
        Presentation presentation,
        Comparison comparison
) {
    public ReviewSkillDetailResponse(SkillDetailResponse skill, List<SkillVersionResponse> versions,
            List<SkillFileResponse> files, String documentationPath, String documentationContent,
            String downloadUrl, String activeVersion, AvatarChange avatarChange, VisibilityChange visibilityChange) {
        this(skill, versions, files, documentationPath, documentationContent, downloadUrl, activeVersion,
                avatarChange, visibilityChange, null, null);
    }
    public ReviewSkillDetailResponse(SkillDetailResponse skill, List<SkillVersionResponse> versions,
            List<SkillFileResponse> files, String documentationPath, String documentationContent,
            String downloadUrl, String activeVersion, AvatarChange avatarChange) {
        this(skill, versions, files, documentationPath, documentationContent, downloadUrl, activeVersion, avatarChange, null);
    }
    @Schema(name = "ReviewPresentation")
    public record Presentation(String displayName, String summary, String overview, String overviewSource) {}
    @Schema(name = "ReviewFileChange")
    public record FileChange(String path, String changeType) {}

    /**
     * 对照两侧的版本事实，供「变更」页签在版本号下显示条目数、体积与本次变更说明。
     *
     * <p>放在 {@link Comparison} 里而不是让页面自己去历史版本列表里找：插件审核只受理一个版本快照，
     * 没有 {@code versions[]} 可查；技能侧虽然有，但页面为了显示两行计数去扫全量历史属于白取。
     * 两侧计数因此都由产出对照的服务直接给出，前端两条链路读同一组字段。
     *
     * @param fileCount 该版本包内条目数
     * @param totalSize 该版本包内总体积（字节）
     * @param changelog 该版本的变更说明；没有填写时为 {@code null}
     */
    @Schema(name = "ReviewVersionStats")
    public record VersionStats(Integer fileCount, Long totalSize, String changelog) {}

    @Schema(name = "ReviewComparison")
    public record Comparison(String baseVersion, Presentation baseline, Presentation current,
            List<FileChange> files, VersionStats baselineStats, VersionStats currentStats) {
        /** 只有展示三段与文件增减、不关心版本事实时的构造入口。 */
        public Comparison(String baseVersion, Presentation baseline, Presentation current, List<FileChange> files) {
            this(baseVersion, baseline, current, files, null, null);
        }
    }
    public record VisibilityChange(String previousVisibility, String requestedVisibility,
            String scanStatus, boolean readyForApproval) {}
    public record AvatarChange(Long candidateId, String currentAvatarUrl, String candidatePreviewUrl,
            String machineStatus, String reviewStatus, boolean readyForApproval, boolean removal) {}
    public ReviewSkillDetailResponse(SkillDetailResponse skill, List<SkillVersionResponse> versions,
            List<SkillFileResponse> files, String documentationPath, String documentationContent,
            String downloadUrl, String activeVersion) {
        this(skill, versions, files, documentationPath, documentationContent, downloadUrl, activeVersion, null);
    }
}
