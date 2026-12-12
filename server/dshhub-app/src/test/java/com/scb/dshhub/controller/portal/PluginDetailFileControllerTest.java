package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.validation.ArchiveLimits;
import com.scb.dshhub.domain.plugin.validation.StagedFileEntry;
import com.scb.dshhub.domain.plugin.validation.StagedFileListing;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import com.scb.dshhub.service.plugin.PluginQueryService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PluginDetailFileControllerTest {
    private final PluginQueryService query = mock(PluginQueryService.class);
    private final ReviewPluginDetailAppService files = mock(ReviewPluginDetailAppService.class);
    private final PluginDetailFileController controller = new PluginDetailFileController(query, files);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test
    void listingUsesDetailVersionAuthorizationBeforeOpeningFiles() {
        when(query.readableFileVersion(eq("team"), eq("demo"), eq("1.0.0"),
                eq("reader"), eq(Map.of()), eq(Set.of())))
                .thenThrow(new DomainForbiddenException("error.plugin.access.denied", "demo"));

        assertThatThrownBy(() -> controller.listing("team", "demo", "1.0.0", "reader",
                Map.of(), null, request)).isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(files);
    }

    @Test
    void listingReturnsAuthorizedVersionFilesWithNoStore() {
        PluginVersion version = mock(PluginVersion.class);
        when(version.getId()).thenReturn(7L);
        when(query.readableFileVersion(eq("team"), eq("demo"), eq("1.0.0"),
                eq("reader"), eq(Map.of()), eq(Set.of()))).thenReturn(version);
        ArchiveLimits limits = new ArchiveLimits(500, 10_000, 1000, 512, 100, 4096);
        when(files.listAuthorizedVersion(eq(version), eq("reader"), any())).thenReturn(
                new StagedFileListing(7L, "sha", Instant.EPOCH, 1, 4, limits,
                        List.of(new StagedFileEntry("index.js", 4, false, false))));

        var response = controller.listing("team", "demo", "1.0.0", "reader", Map.of(), null, request);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody().entries()).hasSize(1);
        assertThat(response.getBody().entries().getFirst().path()).isEqualTo("index.js");
    }

    @Test
    void contentAndDownloadCheckVersionBeforeReadingBytes() {
        when(query.readableFileVersion(eq("team"), eq("demo"), eq("1.0.0"),
                eq("reader"), eq(Map.of()), eq(Set.of())))
                .thenThrow(new DomainForbiddenException("error.plugin.access.denied", "demo"));

        assertThatThrownBy(() -> controller.content("team", "demo", "1.0.0", "index.js",
                "reader", Map.of(), null, request)).isInstanceOf(DomainForbiddenException.class);
        assertThatThrownBy(() -> controller.download("team", "demo", "1.0.0", "index.js",
                "reader", Map.of(), null, request)).isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(files);
    }
}
