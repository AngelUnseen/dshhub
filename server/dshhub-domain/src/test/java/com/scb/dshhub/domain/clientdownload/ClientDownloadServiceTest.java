package com.scb.dshhub.domain.clientdownload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The two invariants the rest of the product depends on: contiguous ordering owned by the server,
 * and exactly one live package per platform.
 */
class ClientDownloadServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T08:00:00Z"), ZoneOffset.UTC);

    private final ClientPlatformRepository platforms = mock(ClientPlatformRepository.class);
    private final ClientDownloadRepository releases = mock(ClientDownloadRepository.class);
    private ClientDownloadService service;

    @BeforeEach
    void setUp() {
        service = new ClientDownloadService(platforms, releases, CLOCK, 20);
        when(platforms.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(releases.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void createPlatformAppendsToTheEndAndRejectsDuplicateIds() {
        when(platforms.count()).thenReturn(2L);
        when(platforms.existsById("windows")).thenReturn(false);

        ClientPlatform created = service.createPlatform("windows", "Windows（64 位）", "Windows 10+", "admin");

        assertThat(created.getSortOrder()).isEqualTo(2);
        assertThat(created.getLabel()).isEqualTo("Windows（64 位）");

        when(platforms.existsById("windows")).thenReturn(true);
        assertThatThrownBy(() -> service.createPlatform("windows", "dup", "dup", "admin"))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    void moveSwapsNeighboursAndRenumbersContiguously() {
        ClientPlatform first = platform("windows", 0);
        ClientPlatform second = platform("windows7", 1);
        ClientPlatform third = platform("founder", 2);
        when(platforms.findAllByOrderBySortOrderAscIdAsc())
                .thenReturn(new ArrayList<>(List.of(first, second, third)));

        List<ClientPlatform> moved = service.movePlatform("founder", "up");

        assertThat(moved).extracting(ClientPlatform::getId).containsExactly("windows", "founder", "windows7");
        assertThat(moved).extracting(ClientPlatform::getSortOrder).containsExactly(0, 1, 2);
    }

    @Test
    void movePastEitherEndIsANoOpRatherThanAnError() {
        ClientPlatform first = platform("windows", 0);
        ClientPlatform second = platform("founder", 1);
        when(platforms.findAllByOrderBySortOrderAscIdAsc())
                .thenReturn(new ArrayList<>(List.of(first, second)));

        assertThat(service.movePlatform("windows", "up")).extracting(ClientPlatform::getId)
                .containsExactly("windows", "founder");
        assertThat(service.movePlatform("founder", "down")).extracting(ClientPlatform::getId)
                .containsExactly("windows", "founder");
    }

    @Test
    void rejectUnknownDirectionInsteadOfSilentlyIgnoringIt() {
        when(platforms.findAllByOrderBySortOrderAscIdAsc()).thenReturn(new ArrayList<>(List.of(platform("windows", 0))));

        assertThatThrownBy(() -> service.movePlatform("windows", "left"))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void publishingRetiresThePreviousLiveVersionAndReportsIt() {
        ClientPlatform platform = platform("windows", 0);
        ClientDownload previous = release("windows", "1.1.0", true);
        when(platforms.findById("windows")).thenReturn(Optional.of(platform));
        when(releases.findByPlatformIdAndVersion("windows", "1.2.0")).thenReturn(Optional.empty());
        when(releases.findLiveForUpdate("windows")).thenReturn(Optional.of(previous));

        ClientDownloadService.PublicationOutcome outcome = service.createRelease(new NewClientRelease(
                "windows", "1.2.0", "dsh-1.2.0.exe", "client-download/windows/1.2.0/abc.exe",
                "application/octet-stream", 1024, "sha", "notes", null, true, "admin"));

        assertThat(outcome.replacedVersion()).isEqualTo("1.1.0");
        assertThat(outcome.release().isPublished()).isTrue();
        assertThat(outcome.release().getReleasedAt()).isEqualTo(LocalDate.of(2026, 12, 13));

        // The retirement has to be flushed before the new row claims the live slot.
        assertThat(previous.isPublished()).isFalse();
        verify(releases).flush();
    }

    @Test
    void uploadingADraftLeavesTheLiveVersionUntouched() {
        ClientPlatform platform = platform("windows", 0);
        when(platforms.findById("windows")).thenReturn(Optional.of(platform));
        when(releases.findByPlatformIdAndVersion("windows", "1.3.0-rc.1")).thenReturn(Optional.empty());

        ClientDownloadService.PublicationOutcome outcome = service.createRelease(new NewClientRelease(
                "windows", "1.3.0-rc.1", "dsh.exe", "key", "application/octet-stream", 10, null, null, null, false, "admin"));

        assertThat(outcome.replacedVersion()).isNull();
        assertThat(outcome.release().isPublished()).isFalse();
        verify(releases, never()).findLiveForUpdate("windows");
    }

    @Test
    void duplicateVersionForTheSamePlatformIsAConflict() {
        ClientPlatform platform = platform("windows", 0);
        when(platforms.findById("windows")).thenReturn(Optional.of(platform));
        when(releases.findByPlatformIdAndVersion("windows", "1.2.0"))
                .thenReturn(Optional.of(release("windows", "1.2.0", true)));

        assertThatThrownBy(() -> service.createRelease(new NewClientRelease(
                "windows", "1.2.0", "dsh.exe", "key", "application/octet-stream", 10, null, null, null, false, "admin")))
                .isInstanceOf(DomainConflictException.class);
    }

    @Test
    void invalidVersionIsRejectedBeforeItReachesTheDatabase() {
        when(platforms.findById("windows")).thenReturn(Optional.of(platform("windows", 0)));

        assertThatThrownBy(() -> service.createRelease(new NewClientRelease(
                "windows", "latest", "dsh.exe", "key", "application/octet-stream", 10, null, null, null, false, "admin")))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void unknownPlatformIsNotFound() {
        when(platforms.findById("solaris")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createRelease(new NewClientRelease(
                "solaris", "1.0.0", "dsh", "key", "application/octet-stream", 10, null, null, null, false, "admin")))
                .isInstanceOf(DomainNotFoundException.class);
    }

    @Test
    void deletingALivePackageRequiresUnpublishingFirst() {
        when(releases.findById(5L)).thenReturn(Optional.of(release("windows", "1.2.0", true)));

        assertThatThrownBy(() -> service.deleteRelease(5L)).isInstanceOf(DomainConflictException.class);
        verify(releases, never()).delete(any());
    }

    @Test
    void deletingAPlatformWithPackagesIsAConflict() {
        when(platforms.findById("windows")).thenReturn(Optional.of(platform("windows", 0)));
        when(releases.existsByPlatformId("windows")).thenReturn(true);

        assertThatThrownBy(() -> service.deletePlatform("windows")).isInstanceOf(DomainConflictException.class);
        verify(platforms, never()).delete(any());
    }

    @Test
    void deletingTheLastPlatformRenumbersTheRest() {
        ClientPlatform first = platform("windows", 0);
        ClientPlatform second = platform("founder", 1);
        when(platforms.findById("windows")).thenReturn(Optional.of(first));
        when(releases.existsByPlatformId("windows")).thenReturn(false);
        when(platforms.findAllByOrderBySortOrderAscIdAsc()).thenReturn(new ArrayList<>(List.of(second)));

        service.deletePlatform("windows");

        verify(platforms).delete(first);
        verify(platforms, org.mockito.Mockito.atLeastOnce()).save(second);
        assertThat(second.getSortOrder()).isEqualTo(0);
    }

    @Test
    void rePublishingAnAlreadyLiveVersionDoesNotRetireItself() {
        ClientDownload live = release("windows", "1.2.0", true);
        when(releases.findById(9L)).thenReturn(Optional.of(live));

        ClientDownloadService.PublicationOutcome outcome = service.setPublished(9L, true);

        assertThat(outcome.replacedVersion()).isNull();
        assertThat(outcome.release().isPublished()).isTrue();
        verify(releases, never()).findLiveForUpdate(any());
    }

    @Test
    void switchingToAnotherVersionReportsTheDisplacedOne() {
        ClientDownload live = release("windows", "1.2.0", true);
        ClientDownload candidate = release("windows", "1.1.0", false);
        when(releases.findById(10L)).thenReturn(Optional.of(candidate));
        when(releases.findLiveForUpdate("windows")).thenReturn(Optional.of(live));

        ClientDownloadService.PublicationOutcome outcome = service.setPublished(10L, true);

        assertThat(outcome.replacedVersion()).isEqualTo("1.2.0");
        assertThat(live.isPublished()).isFalse();
        assertThat(candidate.isPublished()).isTrue();
        verify(releases).flush();
    }

    @Test
    void unpublishingOnlyTouchesTheTargetRow() {
        ClientDownload live = release("windows", "1.2.0", true);
        when(releases.findById(9L)).thenReturn(Optional.of(live));

        ClientDownloadService.PublicationOutcome outcome = service.setPublished(9L, false);

        assertThat(outcome.replacedVersion()).isNull();
        assertThat(outcome.release().isPublished()).isFalse();
        verify(releases, never()).findLiveForUpdate(any());
    }

    private static ClientPlatform platform(String id, int sortOrder) {
        return new ClientPlatform(id, id, id + " 10+", sortOrder, "admin");
    }

    private static ClientDownload release(String platformId, String version, boolean published) {
        return new ClientDownload(platformId, version, version + ".exe", "key-" + version,
                "application/octet-stream", 1024, null, null, LocalDate.of(2026, 12, 1), published, "admin");
    }
}
