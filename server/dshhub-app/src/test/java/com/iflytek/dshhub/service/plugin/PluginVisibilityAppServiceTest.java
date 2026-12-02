package com.iflytek.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginApiException;
import com.iflytek.dshhub.domain.plugin.PluginRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AuditRequestContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class PluginVisibilityAppServiceTest {
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginIndexService index = mock(PluginIndexService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestId = mock(RequestIdAccessor.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-02T00:00:00Z"), ZoneOffset.UTC);
    private final PluginVisibilityAppService service =
            new PluginVisibilityAppService(namespaces, plugins, index, audit, requestId, clock);
    private final PluginVisibilityActor author = PluginVisibilityActor.of("author", Set.of(), false);
    private final AuditRequestContext context = new AuditRequestContext("127.0.0.1", "test");

    @ParameterizedTest
    @CsvSource({"PUBLIC,NAMESPACE_ONLY", "PUBLIC,PRIVATE", "NAMESPACE_ONLY,PRIVATE"})
    void narrowingUpdatesTheLockedPluginAndRecordsAnAudit(PluginVisibility from, PluginVisibility to) {
        Plugin plugin = givenPlugin(from);

        service.narrow("team", "hello", to, "policy", author, context);

        assertThat(plugin.getVisibility()).isEqualTo(to);
        assertThat(plugin.getUpdatedAt()).isEqualTo(clock.instant());
        verify(index).markDirty();
        verify(audit).record(eq("author"), eq("PLUGIN_VISIBILITY_CHANGED"), eq("PLUGIN"), eq(2L),
                any(), eq("127.0.0.1"), eq("test"),
                eq("{\"previous\":\"%s\",\"requested\":\"%s\",\"reasonCode\":\"policy\"}".formatted(from, to)));
    }

    @Test
    void wideningAndRetryLeaveAuditAndIndexUnchanged() {
        Plugin plugin = givenPlugin(PluginVisibility.PRIVATE);

        service.narrow("team", "hello", PluginVisibility.PRIVATE, null, author, context);
        assertThatThrownBy(() -> service.narrow("team", "hello", PluginVisibility.PUBLIC, null, author, context))
                .isInstanceOfSatisfying(PluginApiException.class, error -> {
                    assertThat(error.statusCode()).isEqualTo(409);
                    assertThat(error.errorCode()).isEqualTo("PLUGIN_CONFLICT_VISIBILITY_WIDEN_PENDING");
                });

        assertThat(plugin.getVisibility()).isEqualTo(PluginVisibility.PRIVATE);
        verifyNoInteractions(index, audit);
    }

    private Plugin givenPlugin(PluginVisibility visibility) {
        Namespace namespace = new Namespace("team", "Team", "owner");
        ReflectionTestUtils.setField(namespace, "id", 1L);
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        Plugin plugin = new Plugin(1L, "hello", "dsh-plugin-hello", "author", visibility);
        ReflectionTestUtils.setField(plugin, "id", 2L);
        when(plugins.findLockedListedByNamespaceIdAndSlug(1L, "hello")).thenReturn(List.of(plugin));
        return plugin;
    }
}
