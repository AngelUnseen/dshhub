package com.scb.dshhub.domain.skill;

import java.util.List;
import java.util.Optional;

/**
 * Domain repository contract for skill version history and publication-state queries.
 */
public interface SkillVersionRepository {
    Optional<SkillVersion> findById(Long id);
    default Optional<SkillVersion> findByIdForUpdate(Long id) {
        throw new UnsupportedOperationException("This repository does not provide row locking");
    }
    default Optional<SkillVersionStatus> findStatusByIdAndSkillId(Long id, Long skillId) {
        return findById(id)
                .filter(version -> version.getSkillId().equals(skillId))
                .map(SkillVersion::getStatus);
    }
    List<SkillVersion> findByIdIn(List<Long> ids);
    List<SkillVersion> findBySkillIdIn(List<Long> skillIds);
    default List<SkillVersion> findBySkillIdInAndVersionIn(List<Long> skillIds, List<String> versions) {
        return findBySkillIdIn(skillIds).stream()
                .filter(version -> versions.contains(version.getVersion()))
                .toList();
    }
    List<SkillVersion> findBySkillIdInAndStatus(List<Long> skillIds, SkillVersionStatus status);
    List<SkillVersion> findBySkillId(Long skillId);
    List<SkillVersion> findBySkillIdForUpdate(Long skillId);
    Optional<SkillVersion> findBySkillIdAndVersion(Long skillId, String version);
    List<SkillVersion> findBySkillIdAndStatus(Long skillId, SkillVersionStatus status);

    /**
     * 该技能是否已有过已发布版本（已下架版本按 {@code published_at} 落值仍计入）。
     *
     * <p>提交审核时用于确定申请事项：无基线记首次发布，有基线记版本更新；该判定随任务落库，
     * 读取端不再按当前数据重新推导。
     */
    boolean existsPublishedBySkillId(Long skillId);
    SkillVersion save(SkillVersion version);
    void delete(SkillVersion version);
    void flush();
    void deleteBySkillId(Long skillId);
}
