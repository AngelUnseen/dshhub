package com.iflytek.dshhub.service.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.iflytek.dshhub.domain.audit.AuditLogService;
import com.iflytek.dshhub.domain.namespace.Namespace;
import com.iflytek.dshhub.domain.namespace.NamespaceRepository;
import com.iflytek.dshhub.domain.plugin.Plugin;
import com.iflytek.dshhub.domain.plugin.PluginNamespaceContext;
import com.iflytek.dshhub.domain.plugin.PluginReport;
import com.iflytek.dshhub.domain.plugin.PluginReportReason;
import com.iflytek.dshhub.domain.plugin.PluginReportRepository;
import com.iflytek.dshhub.domain.plugin.PluginVersionRepository;
import com.iflytek.dshhub.domain.plugin.PluginVisibility;
import com.iflytek.dshhub.domain.plugin.PluginVisibilityActor;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.domain.shared.exception.DomainForbiddenException;
import com.iflytek.dshhub.domain.shared.exception.DomainNotFoundException;
import com.iflytek.dshhub.observability.RequestIdAccessor;
import com.iflytek.dshhub.service.AuditRequestContext;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PluginReportAppServiceTest {
    private final NamespaceRepository namespaces = mock(NamespaceRepository.class);
    private final PluginQueryService plugins = mock(PluginQueryService.class);
    private final PluginNamespaceContexts contexts = mock(PluginNamespaceContexts.class);
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginReportRepository reports = mock(PluginReportRepository.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RequestIdAccessor requestIds = mock(RequestIdAccessor.class);
    private final PluginReportAppService service =
            new PluginReportAppService(namespaces, plugins, contexts, versions, reports, audit, requestIds);
    private final Plugin plugin = mock(Plugin.class);
    private final PluginVisibilityActor user = PluginVisibilityActor.of("person", Set.of(), false);
    private final AuditRequestContext request = new AuditRequestContext("127.0.0.1", "test-browser");

    @BeforeEach
    void setUp() {
        Namespace namespace = mock(Namespace.class);
        when(namespace.getId()).thenReturn(42L);
        when(namespaces.findBySlug("team")).thenReturn(Optional.of(namespace));
        when(contexts.contextOf(namespace)).thenReturn(new PluginNamespaceContext(42L, "team", true));
        when(plugins.findListedPlugin(42L, "demo")).thenReturn(Optional.of(plugin));
        when(plugin.getId()).thenReturn(91L);
        when(plugin.getVisibility()).thenReturn(PluginVisibility.PUBLIC);
    }

    @Test
    void repeatedReportsAreStoredAndAuditedIndividuallyWithoutChangingThePlugin() {
        PluginReport first = mock(PluginReport.class);
        PluginReport second = mock(PluginReport.class);
        when(first.getId()).thenReturn(1L);
        when(second.getId()).thenReturn(2L);
        when(reports.save(any())).thenReturn(first, second);
        when(requestIds.current()).thenReturn("trace");
        assertThat(service.submit("team", "demo", "other", " details ", null, user, request)).isEqualTo(1L);
        assertThat(service.submit("team", "demo", "other", " details ", null, user, request)).isEqualTo(2L);

        var capture = ArgumentCaptor.forClass(PluginReport.class);
        verify(reports, times(2)).save(capture.capture());
        assertThat(capture.getAllValues()).allSatisfy(report -> {
            assertThat(report.getPluginId()).isEqualTo(91L);
            assertThat(report.getReporterId()).isEqualTo("person");
            assertThat(report.getReasonCode()).isEqualTo(PluginReportReason.OTHER);
            assertThat(report.getDetails()).isEqualTo("details");
            assertThat(report.getPluginVersion()).isNull();
        });
        for (long id : new long[]{1L, 2L}) {
            verify(audit).record(eq("person"), eq("PLUGIN_REPORT_SUBMITTED"), eq("PLUGIN_REPORT"),
                    eq(id), eq("trace"), eq("127.0.0.1"), eq("test-browser"), any());
        }
    }

    @Test
    void invalidReportsAndReportsForPrivatePluginsDoNotWrite() {
        assertThatThrownBy(() -> service.submit("team", "demo", "other", " ", null, user, request))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.submit("team", "demo", "invalid", null, null, user, request))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> service.submit("team", "demo", "spam", null, "missing", user, request))
                .isInstanceOf(DomainNotFoundException.class);
        when(plugin.getVisibility()).thenReturn(PluginVisibility.PRIVATE);
        assertThatThrownBy(() -> service.submit("team", "demo", "spam", null, null, user, request))
                .isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(reports, audit);
    }
}
