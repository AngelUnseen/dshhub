package com.scb.dshhub.repository;

import com.scb.dshhub.domain.namespace.Namespace;
import com.scb.dshhub.domain.namespace.NamespaceRepository;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.report.SkillReport;
import com.scb.dshhub.domain.review.PromotionRequest;
import com.scb.dshhub.domain.review.ReviewTask;
import com.scb.dshhub.domain.review.ReviewSubjectType;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.skill.Skill;
import com.scb.dshhub.domain.skill.SkillRepository;
import com.scb.dshhub.domain.skill.SkillVersion;
import com.scb.dshhub.domain.skill.SkillVersionRepository;
import com.scb.dshhub.domain.suite.SkillSuite;
import com.scb.dshhub.domain.suite.SkillSuiteRepository;
import com.scb.dshhub.domain.suite.SkillSuiteVersion;
import com.scb.dshhub.domain.suite.SkillSuiteVersionRepository;
import com.scb.dshhub.domain.user.UserAccount;
import com.scb.dshhub.domain.user.UserAccountRepository;
import com.scb.dshhub.dto.GovernanceInboxItemResponse;
import com.scb.dshhub.dto.PromotionResponseDto;
import com.scb.dshhub.dto.ReviewTaskResponse;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;

@Repository
public class JpaGovernanceQueryRepository implements GovernanceQueryRepository {

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entities;
    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final NamespaceRepository namespaceRepository;
    private final UserAccountRepository userAccountRepository;
    private final SkillSuiteRepository suiteRepository;
    private final SkillSuiteVersionRepository suiteVersionRepository;
    private final PluginRepository pluginRepository;

    public JpaGovernanceQueryRepository(SkillRepository skillRepository,
                                        SkillVersionRepository skillVersionRepository,
                                        NamespaceRepository namespaceRepository,
                                        UserAccountRepository userAccountRepository,
                                        SkillSuiteRepository suiteRepository,
                                        SkillSuiteVersionRepository suiteVersionRepository,
                                        PluginRepository pluginRepository) {
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.namespaceRepository = namespaceRepository;
        this.userAccountRepository = userAccountRepository;
        this.suiteRepository = suiteRepository;
        this.suiteVersionRepository = suiteVersionRepository;
        this.pluginRepository = pluginRepository;
    }

    @Override
    public ReviewTaskResponse getReviewTaskResponse(ReviewTask task) {
        return getReviewTaskResponses(List.of(task)).get(0);
    }

    @Override
    public List<ReviewTaskResponse> getReviewTaskResponses(List<ReviewTask> tasks) {
        ReviewReadBundle bundle = loadReviewBundle(tasks);
        return tasks.stream()
                .map(task -> toReviewTaskResponse(task, bundle).withDecision(
                        task.getDecisionMethod() == null ? null : task.getDecisionMethod().name(),
                        task.getDecisionScanTaskId(),
                        task.getAutoPublicationGrantId() == null ? null : task.getAutoPublicationGrantId().toString()))
                .toList();
    }

    @Override
    public PromotionResponseDto getPromotionResponse(PromotionRequest request) {
        return getPromotionResponses(List.of(request)).get(0);
    }

    @Override
    public List<PromotionResponseDto> getPromotionResponses(List<PromotionRequest> requests) {
        PromotionReadBundle bundle = loadPromotionBundle(requests);
        return requests.stream().map(request -> toPromotionResponse(request, bundle)).toList();
    }

    @Override
    public GovernanceInboxItemResponse getReviewInboxItem(ReviewTask task) {
        return getReviewInboxItems(List.of(task)).get(0);
    }

    @Override
    public List<GovernanceInboxItemResponse> getReviewInboxItems(List<ReviewTask> tasks) {
        ReviewReadBundle bundle = loadReviewBundle(tasks);
        return tasks.stream().map(task -> toReviewInboxItem(task, bundle)).toList();
    }

    @Override
    public GovernanceInboxItemResponse getPromotionInboxItem(PromotionRequest request) {
        return getPromotionInboxItems(List.of(request)).get(0);
    }

    @Override
    public List<GovernanceInboxItemResponse> getPromotionInboxItems(List<PromotionRequest> requests) {
        PromotionReadBundle bundle = loadPromotionBundle(requests);
        return requests.stream().map(request -> toPromotionInboxItem(request, bundle)).toList();
    }

    @Override
    public GovernanceInboxItemResponse getReportInboxItem(SkillReport report) {
        return getReportInboxItems(List.of(report)).get(0);
    }

    @Override
    public List<GovernanceInboxItemResponse> getReportInboxItems(List<SkillReport> reports) {
        ReportReadBundle bundle = loadReportBundle(reports);
        return reports.stream().map(report -> toReportInboxItem(report, bundle)).toList();
    }

    private ReviewReadBundle loadReviewBundle(List<ReviewTask> tasks) {
        List<Long> versionIds = distinct(tasks.stream().map(ReviewTask::getSkillVersionId).toList());
        Map<Long, SkillVersion> versionsById = versionIds.isEmpty()
                ? Map.of()
                : skillVersionRepository.findByIdIn(versionIds).stream()
                .collect(Collectors.toMap(SkillVersion::getId, Function.identity()));
        Set<Long> skillIds = new LinkedHashSet<>(distinct(
                versionsById.values().stream().map(SkillVersion::getSkillId).toList()));
        skillIds.addAll(distinct(tasks.stream().map(ReviewTask::getSkillId).toList()));
        Map<Long, Skill> skillsById = skillIds.isEmpty()
                ? Map.of()
                : skillRepository.findByIdIn(List.copyOf(skillIds)).stream()
                .collect(Collectors.toMap(Skill::getId, Function.identity()));
        List<Long> suiteVersionIds = distinct(tasks.stream()
                .filter(this::isSuiteReview)
                .map(ReviewTask::getSubjectVersionId)
                .toList());
        Map<Long, SkillSuiteVersion> suiteVersionsById = suiteVersionIds.isEmpty()
                ? Map.of()
                : suiteVersionRepository.findByIdIn(suiteVersionIds).stream()
                .collect(Collectors.toMap(SkillSuiteVersion::getId, Function.identity()));
        Set<Long> suiteIds = new LinkedHashSet<>(distinct(tasks.stream()
                .filter(this::isSuiteReview)
                .map(ReviewTask::getSubjectId)
                .toList()));
        suiteIds.addAll(suiteVersionsById.values().stream().map(SkillSuiteVersion::getSuiteId).toList());
        Map<Long, SkillSuite> suitesById = suiteIds.isEmpty()
                ? Map.of()
                : suiteRepository.findByIdIn(List.copyOf(suiteIds)).stream()
                .collect(Collectors.toMap(SkillSuite::getId, Function.identity()));
        Set<Long> namespaceIds = new LinkedHashSet<>(distinct(
                skillsById.values().stream().map(Skill::getNamespaceId).toList()));
        namespaceIds.addAll(suitesById.values().stream().map(SkillSuite::getNamespaceId).toList());
        namespaceIds.addAll(distinct(tasks.stream().map(ReviewTask::getNamespaceId).toList()));
        Map<Long, Namespace> namespacesById = namespaceIds.isEmpty()
                ? Map.of()
                : namespaceRepository.findByIdIn(List.copyOf(namespaceIds)).stream()
                .collect(Collectors.toMap(Namespace::getId, Function.identity()));
        List<String> userIds = distinctStrings(tasks.stream()
                .flatMap(task -> java.util.stream.Stream.of(task.getSubmittedBy(), task.getReviewedBy()))
                .filter(Objects::nonNull)
                .toList());
        Map<String, UserAccount> usersById = userIds.isEmpty()
                ? Map.of()
                : userAccountRepository.findByIdIn(userIds).stream()
                .collect(Collectors.toMap(UserAccount::getId, Function.identity()));
        List<Long> pluginIds = distinct(tasks.stream()
                .filter(task -> task.getSubjectType() == ReviewSubjectType.PLUGIN_VERSION)
                .map(ReviewTask::getSubjectId).toList());
        Map<Long, Plugin> pluginsById = pluginIds.isEmpty()
                ? Map.of()
                : pluginRepository.findByIdIn(pluginIds).stream()
                        .collect(Collectors.toMap(Plugin::getId, Function.identity()));
        List<Long> scopeVersionIds = tasks.stream().filter(task -> task.getPluginRequestedVisibility() != null)
                .map(ReviewTask::getSubjectVersionId).filter(Objects::nonNull).distinct().toList();
        Map<Long, String> pluginVersionNames = scopeVersionIds.isEmpty() ? Map.of() : entities.createQuery(
                "select v from PluginVersion v where v.id in :ids", com.scb.dshhub.domain.plugin.PluginVersion.class)
                .setParameter("ids", scopeVersionIds).getResultStream().collect(Collectors.toMap(
                        com.scb.dshhub.domain.plugin.PluginVersion::getId, com.scb.dshhub.domain.plugin.PluginVersion::getVersion));
        return new ReviewReadBundle(
                versionsById, skillsById, suiteVersionsById, suitesById, namespacesById, usersById, pluginsById, pluginVersionNames);
    }

    private PromotionReadBundle loadPromotionBundle(List<PromotionRequest> requests) {
        List<Long> sourceSkillIds = distinct(requests.stream().map(PromotionRequest::getSourceSkillId).toList());
        List<Long> targetSkillIds = distinct(requests.stream().map(PromotionRequest::getTargetSkillId)
                .filter(Objects::nonNull).toList());
        List<Long> allSkillIds = distinct(java.util.stream.Stream.concat(
                sourceSkillIds.stream(), targetSkillIds.stream()).toList());
        Map<Long, Skill> skillsById = allSkillIds.isEmpty()
                ? Map.of()
                : skillRepository.findByIdIn(allSkillIds).stream()
                .collect(Collectors.toMap(Skill::getId, Function.identity()));
        List<Long> sourceVersionIds = distinct(requests.stream().map(PromotionRequest::getSourceVersionId).toList());
        List<Long> latestVersionIds = distinct(targetSkillIds.stream()
                .map(skillsById::get).filter(Objects::nonNull)
                .map(Skill::getLatestVersionId).filter(Objects::nonNull).toList());
        List<Long> allVersionIds = distinct(java.util.stream.Stream.concat(
                sourceVersionIds.stream(), latestVersionIds.stream()).toList());
        Map<Long, SkillVersion> versionsById = allVersionIds.isEmpty()
                ? Map.of()
                : skillVersionRepository.findByIdIn(allVersionIds).stream()
                .collect(Collectors.toMap(SkillVersion::getId, Function.identity()));
        Set<Long> namespaceIds = new LinkedHashSet<>(distinct(requests.stream().map(PromotionRequest::getTargetNamespaceId).toList()));
        namespaceIds.addAll(skillsById.values().stream().map(Skill::getNamespaceId).toList());
        Map<Long, Namespace> namespacesById = namespaceIds.isEmpty()
                ? Map.of()
                : namespaceRepository.findByIdIn(List.copyOf(namespaceIds)).stream()
                .collect(Collectors.toMap(Namespace::getId, Function.identity()));
        List<String> userIds = distinctStrings(requests.stream()
                .flatMap(request -> java.util.stream.Stream.of(request.getSubmittedBy(), request.getReviewedBy()))
                .filter(Objects::nonNull)
                .toList());
        Map<String, UserAccount> usersById = userIds.isEmpty()
                ? Map.of()
                : userAccountRepository.findByIdIn(userIds).stream()
                .collect(Collectors.toMap(UserAccount::getId, Function.identity()));
        return new PromotionReadBundle(skillsById, versionsById, namespacesById, usersById);
    }

    private ReportReadBundle loadReportBundle(List<SkillReport> reports) {
        List<Long> skillIds = distinct(reports.stream().map(SkillReport::getSkillId).toList());
        Map<Long, Skill> skillsById = skillIds.isEmpty()
                ? Map.of()
                : skillRepository.findByIdIn(skillIds).stream()
                .collect(Collectors.toMap(Skill::getId, Function.identity()));
        List<Long> namespaceIds = distinct(reports.stream().map(SkillReport::getNamespaceId).toList());
        Map<Long, Namespace> namespacesById = namespaceIds.isEmpty()
                ? Map.of()
                : namespaceRepository.findByIdIn(namespaceIds).stream()
                .collect(Collectors.toMap(Namespace::getId, Function.identity()));
        return new ReportReadBundle(skillsById, namespacesById);
    }

    private ReviewTaskResponse toReviewTaskResponse(ReviewTask task, ReviewReadBundle bundle) {
        if (isPluginReview(task)) {
            Plugin plugin = require(bundle.pluginsById(), task.getSubjectId(), "error.plugin.notFound");
            Namespace namespace = require(bundle.namespacesById(), task.getNamespaceId(), "namespace.not_found");
            UserAccount author = bundle.usersById().get(task.getSubmittedBy());
            UserAccount reviewer = task.getReviewedBy() == null ? null : bundle.usersById().get(task.getReviewedBy());
            return new ReviewTaskResponse(task.getId(), null, namespace.getSlug(), null, task.getPluginRequestedVisibility() == null ? task.getSubjectVersion() : bundle.pluginVersionNames().get(task.getSubjectVersionId()),
                    task.getStatus().name(), task.getSubmittedBy(), author == null ? null : author.getDisplayName(),
                    task.getReviewedBy(), reviewer == null ? null : reviewer.getDisplayName(),
                    task.getReviewComment(), task.getSubmittedAt(), task.getReviewedAt(), task.getSubjectType().name(),
                    task.getSubjectId(), task.getSubjectVersionId(), plugin.getSlug())
                    .withPresentation(plugin.getPackageName(), null, task.getPluginRequestedVisibility() == null ? "PLUGIN_VERSION" : "VISIBILITY_CHANGE", null);
        }

        if (isSuiteReview(task)) {
            SkillSuite suite = require(bundle.suitesById(), task.getSubjectId(), "error.suite.notFound");
            Namespace namespace = require(bundle.namespacesById(), task.getNamespaceId(), "namespace.not_found");
            UserAccount submittedBy = bundle.usersById().get(task.getSubmittedBy());
            UserAccount reviewedBy = task.getReviewedBy() != null ? bundle.usersById().get(task.getReviewedBy()) : null;
            return new ReviewTaskResponse(
                    task.getId(), null, namespace.getSlug(), null, task.getSubjectVersion(),
                    task.getStatus().name(), task.getSubmittedBy(),
                    submittedBy != null ? submittedBy.getDisplayName() : null,
                    task.getReviewedBy(), reviewedBy != null ? reviewedBy.getDisplayName() : null,
                    task.getReviewComment(), task.getSubmittedAt(), task.getReviewedAt(),
                    task.getSubjectType().name(), task.getSubjectId(),
                    task.getSubjectVersionId(), suite.getSlug());
        }

        Long skillId = task.getSkillId() != null
                ? task.getSkillId()
                : require(bundle.versionsById(), task.getSkillVersionId(), "skill_version.not_found").getSkillId();
        Skill skill = require(bundle.skillsById(), skillId, "skill.not_found");
        Namespace namespace = require(bundle.namespacesById(), task.getNamespaceId(), "namespace.not_found");
        String skillVersion = task.getSubjectType() == ReviewSubjectType.SKILL_METADATA ? null : task.getSkillVersion() != null
                ? task.getSkillVersion()
                : require(bundle.versionsById(), task.getSkillVersionId(), "skill_version.not_found").getVersion();
        UserAccount submittedBy = bundle.usersById().get(task.getSubmittedBy());
        UserAccount reviewedBy = task.getReviewedBy() != null ? bundle.usersById().get(task.getReviewedBy()) : null;
        return new ReviewTaskResponse(
                task.getId(),
                task.getSkillVersionId(),
                namespace.getSlug(),
                skill.getSlug(),
                skillVersion,
                task.getStatus().name(),
                task.getSubmittedBy(),
                submittedBy != null ? submittedBy.getDisplayName() : null,
                task.getReviewedBy(),
                reviewedBy != null ? reviewedBy.getDisplayName() : null,
                task.getReviewComment(),
                task.getSubmittedAt(),
                task.getReviewedAt(),
                subjectType(task), task.getSubjectId() != null ? task.getSubjectId() : skillId,
                task.getSubjectVersionId() != null ? task.getSubjectVersionId() : task.getSkillVersionId(),
                skill.getSlug(), task.getAvatarCandidateId(), task.isAvatarRemoval(),
                task.getPreviousVisibility() == null ? null : task.getPreviousVisibility().name(),
                task.getRequestedVisibility() == null ? null : task.getRequestedVisibility().name()
        );
    }

    private PromotionResponseDto toPromotionResponse(PromotionRequest request, PromotionReadBundle bundle) {
        Skill skill = require(bundle.skillsById(), request.getSourceSkillId(), "skill.not_found");
        SkillVersion version = require(bundle.versionsById(), request.getSourceVersionId(), "skill_version.not_found");
        Namespace sourceNamespace = require(bundle.namespacesById(), skill.getNamespaceId(), "namespace.not_found");
        Namespace targetNamespace = require(bundle.namespacesById(), request.getTargetNamespaceId(), "namespace.not_found");
        UserAccount submittedBy = bundle.usersById().get(request.getSubmittedBy());
        UserAccount reviewedBy = request.getReviewedBy() != null ? bundle.usersById().get(request.getReviewedBy()) : null;
        return new PromotionResponseDto(
                request.getId(),
                request.getSourceSkillId(),
                skill.getDisplayName() != null ? skill.getDisplayName() : skill.getSlug(),
                skill.getSummary(),
                sourceNamespace.getSlug(),
                skill.getSlug(),
                version.getVersion(),
                version.getFileCount(),
                version.getTotalSize(),
                skill.getDownloadCount(),
                skill.getStarCount(),
                targetNamespace.getSlug(),
                request.getTargetSkillId(),
                request.getStatus().name(),
                request.getSubmittedBy(),
                submittedBy != null ? submittedBy.getDisplayName() : null,
                request.getReviewedBy(),
                reviewedBy != null ? reviewedBy.getDisplayName() : null,
                request.getReviewComment(),
                request.getSubmittedAt(),
                request.getReviewedAt(),
                request.getRequestKind().name(),
                targetCurrentVersion(request, bundle),
                request.getTargetVersionId()
        );
    }

    private String targetCurrentVersion(PromotionRequest request, PromotionReadBundle bundle) {
        Skill target = bundle.skillsById().get(request.getTargetSkillId());
        if (target == null || target.getLatestVersionId() == null) {
            return null;
        }
        SkillVersion version = bundle.versionsById().get(target.getLatestVersionId());
        return version != null ? version.getVersion() : null;
    }

    private GovernanceInboxItemResponse toReviewInboxItem(ReviewTask task, ReviewReadBundle bundle) {
        if (task.getSubjectType() == ReviewSubjectType.PLUGIN_VERSION) {
            Plugin plugin = bundle.pluginsById().get(task.getSubjectId());
            Namespace namespace = bundle.namespacesById().get(task.getNamespaceId());
            String namespaceSlug = namespace != null ? namespace.getSlug() : null;
            String pluginSlug = plugin != null ? plugin.getSlug() : null;
            return new GovernanceInboxItemResponse(
                    "REVIEW", task.getId(), join(namespaceSlug, pluginSlug, task.getSubjectVersion()),
                    "Pending plugin review",
                    task.getSubmittedAt() != null ? task.getSubmittedAt().toString() : null,
                    namespaceSlug, null, "PLUGIN", pluginSlug);
        }
        if (isSuiteReview(task)) {
            SkillSuite suite = bundle.suitesById().get(task.getSubjectId());
            Namespace namespace = bundle.namespacesById().get(task.getNamespaceId());
            String namespaceSlug = namespace != null ? namespace.getSlug() : null;
            String suiteSlug = suite != null ? suite.getSlug() : null;
            return new GovernanceInboxItemResponse(
                    "REVIEW", task.getId(), join(namespaceSlug, suiteSlug, task.getSubjectVersion()),
                    "Pending Suite review",
                    task.getSubmittedAt() != null ? task.getSubmittedAt().toString() : null,
                    namespaceSlug, null, "SUITE", suiteSlug);
        }
        SkillVersion version = task.getSkillVersionId() != null
                ? bundle.versionsById().get(task.getSkillVersionId()) : null;
        Long skillId = task.getSkillId() != null ? task.getSkillId()
                : version != null ? version.getSkillId() : null;
        Skill skill = skillId != null ? bundle.skillsById().get(skillId) : null;
        Namespace namespace = skill != null ? bundle.namespacesById().get(skill.getNamespaceId()) : null;
        String namespaceSlug = namespace != null ? namespace.getSlug() : null;
        String skillSlug = skill != null ? skill.getSlug() : null;
        String versionName = version != null ? version.getVersion() : null;
        return new GovernanceInboxItemResponse(
                "REVIEW",
                task.getId(),
                join(namespaceSlug, skillSlug, versionName),
                "Pending review",
                task.getSubmittedAt() != null ? task.getSubmittedAt().toString() : null,
                namespaceSlug,
                skillSlug
        );
    }

    private GovernanceInboxItemResponse toPromotionInboxItem(PromotionRequest request, PromotionReadBundle bundle) {
        Skill skill = bundle.skillsById().get(request.getSourceSkillId());
        SkillVersion version = bundle.versionsById().get(request.getSourceVersionId());
        Namespace sourceNamespace = skill != null ? bundle.namespacesById().get(skill.getNamespaceId()) : null;
        Namespace targetNamespace = bundle.namespacesById().get(request.getTargetNamespaceId());
        String sourceSlug = sourceNamespace != null ? sourceNamespace.getSlug() : null;
        String skillSlug = skill != null ? skill.getSlug() : null;
        String targetSlug = targetNamespace != null ? targetNamespace.getSlug() : null;
        String versionName = version != null ? version.getVersion() : null;
        return new GovernanceInboxItemResponse(
                "PROMOTION",
                request.getId(),
                join(sourceSlug, skillSlug, versionName),
                targetSlug != null ? "Promote to @" + targetSlug : "Pending promotion",
                request.getSubmittedAt() != null ? request.getSubmittedAt().toString() : null,
                sourceSlug,
                skillSlug
        );
    }

    private GovernanceInboxItemResponse toReportInboxItem(SkillReport report, ReportReadBundle bundle) {
        Skill skill = bundle.skillsById().get(report.getSkillId());
        Namespace namespace = bundle.namespacesById().get(report.getNamespaceId());
        String namespaceSlug = namespace != null ? namespace.getSlug() : null;
        String skillSlug = skill != null ? skill.getSlug() : null;
        return new GovernanceInboxItemResponse(
                "REPORT",
                report.getId(),
                join(namespaceSlug, skillSlug, null),
                report.getReason(),
                report.getCreatedAt() != null ? report.getCreatedAt().toString() : null,
                namespaceSlug,
                skillSlug
        );
    }

    private <K, V> V require(Map<K, V> values, K key, String code) {
        V value = values.get(key);
        if (value == null) {
            throw new DomainNotFoundException(code, key);
        }
        return value;
    }

    private List<Long> distinct(Collection<Long> ids) {
        return ids.stream().filter(Objects::nonNull).distinct().toList();
    }

    private List<String> distinctStrings(Collection<String> ids) {
        return ids.stream().filter(Objects::nonNull).distinct().toList();
    }

    private String join(String namespaceSlug, String skillSlug, String version) {
        String path = namespaceSlug != null && skillSlug != null ? namespaceSlug + "/" + skillSlug : "Unknown target";
        return version != null ? path + "@" + version : path;
    }

    private boolean isSuiteReview(ReviewTask task) {
        return task.getSubjectType() == ReviewSubjectType.SUITE_VERSION;
    }

    private boolean isPluginReview(ReviewTask task) {
        return task.getSubjectType() == ReviewSubjectType.PLUGIN_VERSION;
    }

    private String subjectType(ReviewTask task) {
        return task.getSubjectType() != null
                ? task.getSubjectType().name()
                : ReviewSubjectType.SKILL_VERSION.name();
    }

    private record ReviewReadBundle(Map<Long, SkillVersion> versionsById,
                                    Map<Long, Skill> skillsById,
                                    Map<Long, SkillSuiteVersion> suiteVersionsById,
                                    Map<Long, SkillSuite> suitesById,
                                    Map<Long, Namespace> namespacesById,
                                    Map<String, UserAccount> usersById,
                                    Map<Long, Plugin> pluginsById, Map<Long, String> pluginVersionNames) {
    }

    private record PromotionReadBundle(Map<Long, Skill> skillsById,
                                       Map<Long, SkillVersion> versionsById,
                                       Map<Long, Namespace> namespacesById,
                                       Map<String, UserAccount> usersById) {
    }

    private record ReportReadBundle(Map<Long, Skill> skillsById,
                                    Map<Long, Namespace> namespacesById) {
    }
}
