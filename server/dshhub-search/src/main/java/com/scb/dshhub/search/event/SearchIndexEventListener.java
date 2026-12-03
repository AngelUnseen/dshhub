package com.scb.dshhub.search.event;

import com.scb.dshhub.domain.event.SkillPublishedEvent;
import com.scb.dshhub.domain.event.SkillVisibilityChangedEvent;
import com.scb.dshhub.domain.event.SkillStatusChangedEvent;
import com.scb.dshhub.domain.event.SkillVersionYankedEvent;
import com.scb.dshhub.domain.skill.SkillStatus;
import com.scb.dshhub.search.SearchIndexService;
import com.scb.dshhub.search.SearchRebuildService;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Reacts to committed skill lifecycle events and keeps the search index synchronized.
 */
@Component
public class SearchIndexEventListener {

    private final SearchRebuildService searchRebuildService;
    private final SearchIndexService searchIndexService;

    public SearchIndexEventListener(
            SearchRebuildService searchRebuildService,
            SearchIndexService searchIndexService) {
        this.searchRebuildService = searchRebuildService;
        this.searchIndexService = searchIndexService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Async("dshhubEventExecutor")
    public void onSkillPublished(SkillPublishedEvent event) {
        searchRebuildService.rebuildBySkill(event.skillId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Async("dshhubEventExecutor")
    public void onSkillVisibilityChanged(SkillVisibilityChangedEvent event) {
        searchRebuildService.rebuildBySkill(event.skillId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Async("dshhubEventExecutor")
    public void onSkillVersionYanked(SkillVersionYankedEvent event) {
        searchRebuildService.rebuildBySkill(event.skillId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Async("dshhubEventExecutor")
    public void onSkillStatusChanged(SkillStatusChangedEvent event) {
        if (event.newStatus() == SkillStatus.ARCHIVED) {
            searchIndexService.remove(event.skillId());
        } else {
            searchRebuildService.rebuildBySkill(event.skillId());
        }
    }
}
