package com.scb.dshhub.domain.clientdownload;

import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Platform and package lifecycle for the DSH desktop client.
 *
 * <p>Two invariants live here rather than in the controllers:
 * <ul>
 *   <li>ordering is contiguous and owned by the server — moves take a row and a direction, never
 *       an absolute index, so concurrent edits cannot leave holes;</li>
 *   <li>a platform offers at most one live package — going live retires whatever was live before
 *       and reports the retired version so the UI can tell the operator what it replaced.</li>
 * </ul>
 */
@Service
public class ClientDownloadService {

    /** Kept in sync with the front-end form check so both sides reject the same inputs. */
    private static final Pattern VERSION_PATTERN = Pattern.compile("\\d+\\.\\d+\\.\\d+(?:[-+][0-9A-Za-z.-]+)?");

    private final ClientPlatformRepository platformRepository;
    private final ClientDownloadRepository downloadRepository;
    private final Clock clock;
    private final int maxPlatforms;

    public ClientDownloadService(ClientPlatformRepository platformRepository,
                                 ClientDownloadRepository downloadRepository,
                                 Clock clock,
                                 @Value("${dshhub.client-download.max-platforms:20}") int maxPlatforms) {
        this.platformRepository = platformRepository;
        this.downloadRepository = downloadRepository;
        this.clock = clock;
        this.maxPlatforms = maxPlatforms;
    }

    /** Result of a publish/unpublish: the row as it now stands plus what it displaced. */
    public record PublicationOutcome(ClientDownload release, String replacedVersion) {
    }

    @Transactional(readOnly = true)
    public List<ClientPlatform> listPlatforms() {
        return platformRepository.findAllByOrderBySortOrderAscIdAsc();
    }

    @Transactional(readOnly = true)
    public List<ClientDownload> listReleases() {
        return downloadRepository.findAllByOrderByReleasedAtDescIdDesc();
    }

    @Transactional(readOnly = true)
    public List<ClientDownload> listLiveReleases() {
        return downloadRepository.findAllByPublishedTrue();
    }

    @Transactional(readOnly = true)
    public List<ClientDownload> listReleasesFor(String platformId) {
        return downloadRepository.findByPlatformIdOrderByReleasedAtDescIdDesc(platformId);
    }

    @Transactional(readOnly = true)
    public ClientPlatform requirePlatform(String id) {
        return platformRepository.findById(id)
                .orElseThrow(() -> new DomainNotFoundException("client.download.platform.notFound", id));
    }

    @Transactional(readOnly = true)
    public ClientDownload requireRelease(long id) {
        return downloadRepository.findById(id)
                .orElseThrow(() -> new DomainNotFoundException("client.download.release.notFound", id));
    }

    /** Live package for a platform, used by the public catalogue and the download endpoint. */
    @Transactional(readOnly = true)
    public Optional<ClientDownload> findLiveRelease(String platformId) {
        return downloadRepository.findByPlatformIdAndPublishedTrue(platformId);
    }

    @Transactional
    public ClientPlatform createPlatform(String id, String label, String requirement, String operator) {
        if (platformRepository.existsById(id)) {
            throw new DomainConflictException("client.download.platform.exists", id);
        }
        if (platformRepository.count() >= maxPlatforms) {
            throw new DomainBadRequestException("client.download.platform.tooMany", maxPlatforms);
        }
        // New platforms append: order stays contiguous and nobody types a position.
        ClientPlatform created = new ClientPlatform(id, label, requirement, (int) platformRepository.count(), operator);
        try {
            return platformRepository.save(created);
        } catch (DataIntegrityViolationException ex) {
            throw new DomainConflictException("client.download.platform.exists", id);
        }
    }

    @Transactional
    public ClientPlatform updatePlatform(String id, String label, String requirement, String operator) {
        ClientPlatform platform = requirePlatform(id);
        platform.rename(label, requirement, operator);
        return platformRepository.save(platform);
    }

    @Transactional
    public void deletePlatform(String id) {
        ClientPlatform platform = requirePlatform(id);
        if (downloadRepository.existsByPlatformId(id)) {
            // Packages embed storage keys and download counts; deleting them silently would lose
            // both. The operator clears the list first, deliberately.
            throw new DomainConflictException("client.download.platform.hasReleases", platform.getLabel());
        }
        platformRepository.delete(platform);
        platformRepository.flush();
        renumber(platformRepository.findAllByOrderBySortOrderAscIdAsc());
    }

    /**
     * Swaps a platform with its neighbour and renumbers the whole list to 0..n-1. A move past
     * either end is a no-op rather than an error: the arrows are disabled there, but a stale tab
     * must not fail the request.
     */
    @Transactional
    public List<ClientPlatform> movePlatform(String id, String rawDirection) {
        ClientPlatformMoveDirection direction = ClientPlatformMoveDirection.parse(rawDirection);
        if (direction == null) {
            throw new DomainBadRequestException("client.download.platform.invalidDirection", rawDirection);
        }
        List<ClientPlatform> ordered = new ArrayList<>(platformRepository.findAllByOrderBySortOrderAscIdAsc());
        int index = indexOf(ordered, id);
        int target = direction == ClientPlatformMoveDirection.UP ? index - 1 : index + 1;
        if (target < 0 || target >= ordered.size()) {
            return renumber(ordered);
        }
        ClientPlatform moved = ordered.remove(index);
        ordered.add(target, moved);
        return renumber(ordered);
    }

    @Transactional
    public PublicationOutcome createRelease(NewClientRelease input) {
        requirePlatform(input.platformId());
        String version = normalizeVersion(input.version());
        if (downloadRepository.findByPlatformIdAndVersion(input.platformId(), version).isPresent()) {
            throw new DomainConflictException("client.download.release.exists", input.platformId(), version);
        }
        String replacedVersion = input.published() ? retireLive(input.platformId()) : null;
        ClientDownload release = new ClientDownload(
                input.platformId(),
                version,
                input.fileName(),
                input.objectKey(),
                input.contentType(),
                input.sizeBytes(),
                input.sha256(),
                input.releaseNotes(),
                input.releasedAt() != null ? input.releasedAt() : LocalDate.now(clock),
                input.published(),
                input.createdBy()
        );
        try {
            return new PublicationOutcome(downloadRepository.save(release), replacedVersion);
        } catch (DataIntegrityViolationException ex) {
            // Either the version raced another upload or two publishes collided on the live slot.
            throw new DomainConflictException("client.download.release.exists", input.platformId(), version);
        }
    }

    @Transactional
    public PublicationOutcome setPublished(long id, boolean published) {
        ClientDownload release = requireRelease(id);
        if (release.isPublished() == published) {
            return new PublicationOutcome(release, null);
        }
        if (!published) {
            release.unpublish();
            return new PublicationOutcome(downloadRepository.save(release), null);
        }
        String replacedVersion = retireLive(release.getPlatformId());
        release.publish();
        return new PublicationOutcome(downloadRepository.save(release), replacedVersion);
    }

    /** Deletes a retired package; the live one must be taken down first so the landing page never
     * points at a row that no longer exists. */
    @Transactional
    public ClientDownload deleteRelease(long id) {
        ClientDownload release = requireRelease(id);
        if (release.isPublished()) {
            throw new DomainConflictException("client.download.release.published", release.getVersion());
        }
        downloadRepository.delete(release);
        return release;
    }

    @Transactional
    public void recordDownload(Long id) {
        downloadRepository.incrementDownloadCount(id);
    }

    /** Takes the platform's live row down, if any, and returns the version that was retired. */
    private String retireLive(String platformId) {
        Optional<ClientDownload> live = downloadRepository.findLiveForUpdate(platformId);
        if (live.isEmpty()) {
            return null;
        }
        ClientDownload previous = live.get();
        previous.unpublish();
        downloadRepository.save(previous);
        // The live-slot index is immediate: the retirement must hit the database before the
        // caller's row claims the slot, otherwise the flush order is up to Hibernate.
        downloadRepository.flush();
        return previous.getVersion();
    }

    private List<ClientPlatform> renumber(List<ClientPlatform> ordered) {
        for (int index = 0; index < ordered.size(); index += 1) {
            ordered.get(index).placeAt(index);
        }
        return ordered.stream().map(platformRepository::save).toList();
    }

    private int indexOf(List<ClientPlatform> ordered, String id) {
        for (int index = 0; index < ordered.size(); index += 1) {
            if (ordered.get(index).getId().equals(id)) {
                return index;
            }
        }
        throw new DomainNotFoundException("client.download.platform.notFound", id);
    }

    private String normalizeVersion(String raw) {
        String version = raw == null ? "" : raw.trim();
        if (!VERSION_PATTERN.matcher(version).matches()) {
            throw new DomainBadRequestException("client.download.release.invalidVersion", version);
        }
        return version;
    }
}
