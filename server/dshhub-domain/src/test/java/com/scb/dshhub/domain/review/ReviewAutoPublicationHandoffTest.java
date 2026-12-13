package com.scb.dshhub.domain.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.event.PluginReviewSubmittedEvent;
import com.scb.dshhub.domain.event.ReviewSubmittedEvent;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

/**
 * The fallback announcement follows the task's subject type: skills reach the Skill notification
 * listener, plugins the plugin one. A plugin announced through {@link ReviewSubmittedEvent} would
 * silently notify nobody, because that listener looks the Skill up by id and finds none.
 */
class ReviewAutoPublicationHandoffTest {

    private static final Long NAMESPACE_ID = 1L;
    private static final Long TASK_ID = 11L;
    private static final String SUBMITTER = "member";

    private final ReviewTaskRepository tasks = mock(ReviewTaskRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final ReviewAutoPublicationHandoff handoff =
            new ReviewAutoPublicationHandoff(tasks, events);

    @BeforeEach
    void wirePlugins() {
        handoff.setPluginRepository(plugins);
    }

    @Test
    @DisplayName("插件任务降级：播报插件事件并带上包名")
    void pluginTaskAnnouncesThroughThePluginEvent() {
        ReviewTask task = ReviewTask.forPluginVersion(37L, 21L, NAMESPACE_ID, "1.0.0", SUBMITTER,
                ReviewKind.FIRST_PUBLISH);
        setId(task, TASK_ID);
        Plugin plugin = new Plugin(NAMESPACE_ID, "demo", "dsh-plugin-demo", SUBMITTER,
                PluginVisibility.NAMESPACE_ONLY);
        when(plugins.findById(21L)).thenReturn(Optional.of(plugin));
        when(tasks.markPendingManualReviewNotified(TASK_ID)).thenReturn(1);

        handoff.handOff(task);

        verify(tasks).cancelPendingAutoPublication(TASK_ID);
        var published = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(published.capture());
        assertThat(published.getValue()).isInstanceOf(PluginReviewSubmittedEvent.class);
        PluginReviewSubmittedEvent event = (PluginReviewSubmittedEvent) published.getValue();
        assertThat(event.reviewId()).isEqualTo(TASK_ID);
        assertThat(event.namespaceId()).isEqualTo(NAMESPACE_ID);
        assertThat(event.packageName()).isEqualTo("dsh-plugin-demo");
        assertThat(event.version()).isEqualTo("1.0.0");
        verify(events, never()).publishEvent(any(ReviewSubmittedEvent.class));
    }

    @Test
    @DisplayName("技能任务降级：仍走原来的技能审任务事件")
    void skillTaskKeepsTheSkillEvent() {
        ReviewTask task = new ReviewTask(70L, 7L, NAMESPACE_ID, "1.0.0", SUBMITTER);
        setId(task, TASK_ID);
        when(tasks.markPendingManualReviewNotified(TASK_ID)).thenReturn(1);

        handoff.handOff(task);

        var published = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(published.capture());
        assertThat(published.getValue()).isInstanceOf(ReviewSubmittedEvent.class);
        ReviewSubmittedEvent event = (ReviewSubmittedEvent) published.getValue();
        assertThat(event.skillId()).isEqualTo(7L);
        assertThat(event.versionId()).isEqualTo(70L);
        verify(events, never()).publishEvent(any(PluginReviewSubmittedEvent.class));
    }

    @Test
    @DisplayName("已播报过的任务不重复通知，重复降级也不再取消一次")
    void secondHandOffDoesNotAnnounceAgain() {
        ReviewTask task = ReviewTask.forPluginVersion(37L, 21L, NAMESPACE_ID, "1.0.0", SUBMITTER,
                ReviewKind.FIRST_PUBLISH);
        setId(task, TASK_ID);
        when(tasks.markPendingManualReviewNotified(TASK_ID)).thenReturn(0);

        handoff.handOff(task);

        verify(tasks, never()).findByNamespaceIdAndSubmittedByAndStatus(any(), anyString(), any());
        verify(events, never()).publishEvent(any());
    }

    private static void setId(Object entity, Long id) {
        try {
            var field = entity.getClass().getDeclaredField("id");
            field.setAccessible(true);
            field.set(entity, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot set the task id", e);
        }
    }
}
