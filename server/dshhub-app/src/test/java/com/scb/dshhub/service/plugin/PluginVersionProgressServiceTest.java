package com.scb.dshhub.service.plugin;

import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.namespace.NamespaceRole;
import com.scb.dshhub.domain.plugin.Plugin;
import com.scb.dshhub.domain.plugin.PluginRepository;
import com.scb.dshhub.domain.plugin.PluginSourceType;
import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.PluginVersionRepository;
import com.scb.dshhub.domain.plugin.PluginVisibility;
import com.scb.dshhub.domain.plugin.scan.PluginScanReportRepository;
import com.scb.dshhub.domain.plugin.submit.PluginSubmitSource;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PluginVersionProgressServiceTest {
    private final PluginVersionRepository versions = mock(PluginVersionRepository.class);
    private final PluginRepository plugins = mock(PluginRepository.class);
    private final PluginVersionProgressService service = new PluginVersionProgressService(
            versions, plugins, mock(PluginScanReportRepository.class));

    @Test
    void authorAndNamespaceAdminCanReadVersionProgress() {
        PluginVersion version = PluginVersion.newSubmission(3L, "1.0.0", PluginSourceType.NPM,
                PluginSubmitSource.NPM, "author");
        ReflectionTestUtils.setField(version, "id", 7L);
        Plugin plugin = new Plugin(9L, "demo", "demo", "author", PluginVisibility.PUBLIC);
        ReflectionTestUtils.setField(plugin, "id", 3L);
        when(versions.findById(7L)).thenReturn(Optional.of(version));
        when(plugins.findById(3L)).thenReturn(Optional.of(plugin));

        assertThat(service.get(7L, "author", Map.of()).status()).isEqualTo("DRAFT");
        assertThat(service.get(7L, "admin", Map.of(9L, NamespaceRole.ADMIN)).versionId()).isEqualTo(7L);
        assertThatThrownBy(() -> service.get(7L, "stranger", Map.of()))
                .isInstanceOf(LocalizedDomainException.class);
    }
}
