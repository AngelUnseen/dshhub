package com.scb.dshhub.domain.skill.service;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillRepository;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Resolves ambiguous namespace-slug pairs to the most appropriate skill record for the caller.
 *
 * <p>同名 slug 在库里可能同时存在「已上架」与「未上架」记录（个人上传的 PRIVATE 版本、
 * 空间内的草稿）。默认只解析出「自己的」或「已上架」的那条，未上架记录对其他人等同不存在；
 * {@code includeUnpublished} 供平台审核角色放开这一限制，让审核能在详情页打开别人待审的技能。
 */
@Service
public class SkillSlugResolutionService {

    public enum Preference {
        CURRENT_USER,
        PUBLISHED
    }

    /** 多条候选里取最新一条：id 自增，越大越新。 */
    private static final Comparator<Skill> NEWEST_FIRST = Comparator
            .comparing(Skill::getId, Comparator.nullsFirst(Comparator.naturalOrder()))
            .reversed();

    private final SkillRepository skillRepository;

    public SkillSlugResolutionService(SkillRepository skillRepository) {
        this.skillRepository = skillRepository;
    }

    public Skill resolve(Long namespaceId, String slug, String currentUserId, Preference preference) {
        return resolve(namespaceId, slug, currentUserId, preference, false);
    }

    /**
     * @param includeUnpublished 调用方是否具备平台审核身份（{@code SKILL_ADMIN} / {@code SUPER_ADMIN}）。
     *                           为 {@code true} 时，已上架 / 自己的记录都不存在也会回落到未上架记录，
     *                           由后续可见性判定决定能否真正读取。
     */
    public Skill resolve(Long namespaceId, String slug, String currentUserId, Preference preference,
                         boolean includeUnpublished) {
        List<Skill> skills = skillRepository.findByNamespaceIdAndSlug(namespaceId, slug);
        if (skills.isEmpty()) {
            throw new DomainBadRequestException("error.skill.notFound", slug);
        }

        Optional<Skill> ownSkill = currentUserId == null
                ? Optional.empty()
                : skills.stream().filter(skill -> currentUserId.equals(skill.getOwnerId())).findFirst();
        Optional<Skill> publishedSkill = skills.stream()
                .filter(skill -> skill.getLatestVersionId() != null && !skill.isHidden())
                .findFirst();
        Optional<Skill> anySkill = includeUnpublished
                ? skills.stream().sorted(NEWEST_FIRST).findFirst()
                : Optional.empty();

        if (preference == Preference.CURRENT_USER) {
            return ownSkill.or(() -> publishedSkill).or(() -> anySkill)
                    .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", slug));
        }

        return publishedSkill.or(() -> ownSkill).or(() -> anySkill)
                .orElseThrow(() -> new DomainBadRequestException("error.skill.notFound", slug));
    }
}
