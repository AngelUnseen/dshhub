package com.scb.dshhub.domain.review;

import com.scb.dshhub.domain.event.PluginReviewSubmittedEvent;
import com.scb.dshhub.domain.event.ReviewSubmittedEvent;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Returns review tasks that lost team-only automatic publication eligibility to the normal queue.
 *
 * <p>Cancellation is irreversible and is written with conditional updates rather than by mutating a
 * managed task, so it neither bumps the review optimistic version nor races a human decision. The
 * submission event is emitted only by the transaction that first flips the notification marker,
 * which keeps fallback notification to exactly once per task. The event follows the task's subject
 * type: skills announce {@link ReviewSubmittedEvent}, plugins announce
 * {@link PluginReviewSubmittedEvent}, because the two notification listeners resolve recipients
 * from different carriers.
 */
@Service
public class ReviewAutoPublicationHandoff {

    private final ReviewTaskRepository reviewTaskRepository;
    private final ApplicationEventPublisher eventPublisher;
    private PluginRepository pluginRepository;

    public ReviewAutoPublicationHandoff(ReviewTaskRepository reviewTaskRepository,
                                        ApplicationEventPublisher eventPublisher) {
        this.reviewTaskRepository = reviewTaskRepository;
        this.eventPublisher = eventPublisher;
    }

    /** Optional so the skill-only contexts (and their slice tests) stay free of plugin beans. */
    @Autowired(required = false)
    public void setPluginRepository(PluginRepository pluginRepository) {
        this.pluginRepository = pluginRepository;
    }

    /**
     * Cancels every pending eligible task submitted by a member in one namespace. Callers must hold
     * the namespace row lock so this serializes with automatic approval.
     */
    public int handOffMember(Long namespaceId, String userId) {
        List<ReviewTask> pending = reviewTaskRepository.findByNamespaceIdAndSubmittedByAndStatus(
                namespaceId, userId, ReviewTaskStatus.PENDING);
        int handedOff = 0;
        for (ReviewTask task : pending) {
            if (task.getAutoPublicationGrantId() != null && !task.isAutoPublicationCancelled()) {
                handOff(task);
                handedOff++;
            }
        }
        return handedOff;
    }

    /** Cancels one task's automatic eligibility and announces it to normal reviewers once. */
    public void handOff(ReviewTask task) {
        reviewTaskRepository.cancelPendingAutoPublication(task.getId());
        if (reviewTaskRepository.markPendingManualReviewNotified(task.getId()) == 1) {
            publishSubmitted(task);
        }
    }

    private void publishSubmitted(ReviewTask task) {
        if (task.getSubjectType() == ReviewSubjectType.PLUGIN_VERSION) {
            eventPublisher.publishEvent(new PluginReviewSubmittedEvent(
                    task.getId(),
                    task.getNamespaceId(),
                    packageName(task.getSubjectId()),
                    task.getSubjectVersion(),
                    Instant.now()));
            return;
        }
        eventPublisher.publishEvent(new ReviewSubmittedEvent(
                task.getId(),
                task.getSkillId(),
                task.getSkillVersionId(),
                task.getSubmittedBy(),
                task.getNamespaceId()));
    }

    /** Never null: the notification listener puts this value straight into a non-null map. */
    private String packageName(Long pluginId) {
        if (pluginRepository == null) {
            return "";
        }
        return pluginRepository.findById(pluginId).map(Plugin::getPackageName).orElse("");
    }
}
