package com.scb.dshhub.controller.portal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;


import com.scb.dshhub.domain.plugin.PluginVersion;
import com.scb.dshhub.domain.plugin.index.PluginPublicUrlBuilder;
import com.scb.dshhub.domain.shared.exception.DomainForbiddenException;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginFileResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.service.ReviewPluginDetailAppService;
import com.scb.dshhub.service.plugin.PluginLabelAppService;
import com.scb.dshhub.service.plugin.PluginQueryService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

class PluginControllerFileEndpointsTest {
    private final PluginQueryService query = mock(PluginQueryService.class);
    private final PluginLabelAppService labels = mock(PluginLabelAppService.class);
    private final PluginPublicUrlBuilder publicUrls =
            new PluginPublicUrlBuilder("https://hub.example", "/");
    private final ReviewPluginDetailAppService files = mock(ReviewPluginDetailAppService.class);
    private final ApiResponseFactory responses = new ApiResponseFactory(new StaticMessageSource(),
            Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC), mock(RequestIdAccessor.class));
    private final PluginController controller =
            new PluginController(query, labels, publicUrls, files, responses);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test
    void listingUsesDetailVersionAuthorizationBeforeOpeningFiles() {
        when(query.readableFileVersion(eq("team"), eq("demo"), eq("1.0.0"),
                eq("reader"), eq(Map.of()), eq(Set.of())))
                .thenThrow(new DomainForbiddenException("error.plugin.access.denied", "demo"));

        assertThatThrownBy(() -> controller.listFiles("team", "demo", "1.0.0", "reader",
                Map.of(), null)).isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(files);
    }

    @Test
    void listingReturnsAuthorizedVersionFilesWithNoStore() {
        PluginVersion version = mock(PluginVersion.class);
        when(version.getId()).thenReturn(7L);
        when(query.readableFileVersion(eq("team"), eq("demo"), eq("1.0.0"),
                eq("reader"), eq(Map.of()), eq(Set.of()))).thenReturn(version);
        PluginFileResponse file = new PluginFileResponse(11L, "index.js", 4L,
                "application/javascript", "abc123", false);
        when(files.listAuthorizedVersionFiles(eq(version), eq("reader"))).thenReturn(List.of(file));

        var response = controller.listFiles("team", "demo", "1.0.0", "reader", Map.of(), null);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody().code()).isZero();
        assertThat(response.getBody().data()).hasSize(1);
        assertThat(response.getBody().data().getFirst().filePath()).isEqualTo("index.js");
        assertThat(response.getBody().data().getFirst().binary()).isFalse();
    }

    @Test
    void contentChecksVersionBeforeReadingBytes() {
        when(query.readableFileVersion(eq("team"), eq("demo"), eq("1.0.0"),
                eq("reader"), eq(Map.of()), eq(Set.of())))
                .thenThrow(new DomainForbiddenException("error.plugin.access.denied", "demo"));

        assertThatThrownBy(() -> controller.getPluginFile("team", "demo", "1.0.0", "index.js",
                "reader", Map.of(), null)).isInstanceOf(DomainForbiddenException.class);
        verifyNoInteractions(files);
    }
}
