package com.scb.dshhub.service;

import com.scb.dshhub.domain.audit.AuditAction;
import com.scb.dshhub.domain.audit.AuditDetail;
import com.scb.dshhub.domain.audit.AuditLogService;
import com.scb.dshhub.domain.clientdownload.ClientDownload;
import com.scb.dshhub.domain.clientdownload.ClientDownloadService;
import com.scb.dshhub.domain.clientdownload.ClientPlatform;
import com.scb.dshhub.domain.clientdownload.NewClientRelease;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.shared.exception.DomainPayloadTooLargeException;
import com.scb.dshhub.dto.AdminClientDownloadsResponse;
import com.scb.dshhub.dto.AppUpdateCheckResponse;
import com.scb.dshhub.dto.ClientDownloadCatalogueResponse;
import com.scb.dshhub.dto.ClientPlatformCreateRequest;
import com.scb.dshhub.dto.ClientPlatformDownloadResponse;
import com.scb.dshhub.dto.ClientPlatformMoveRequest;
import com.scb.dshhub.dto.ClientPlatformResponse;
import com.scb.dshhub.dto.ClientPlatformUpdateRequest;
import com.scb.dshhub.dto.ClientReleaseMutationResponse;
import com.scb.dshhub.dto.ClientReleaseResponse;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.storage.StorageAccessException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Application layer for the DSH client download catalogue.
 *
 * <p>Responsibilities kept out of the controllers: storage keys and the sha256 digest, the
 * presigned-then-stream download fallback, audit trail, and the mapping to API payloads. The
 * business invariants (one live package per platform, contiguous ordering) stay in
 * {@link ClientDownloadService}.
 */
@Service
public class ClientDownloadAppService {

    private static final String PLATFORM_TARGET = "CLIENT_PLATFORM";
    private static final String RELEASE_TARGET = "CLIENT_DOWNLOAD";
    private static final String STORAGE_PREFIX = "client-download/";
    private static final String FILE_PATH = "/api/v1/client-downloads/";
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    private static final Duration PRESIGN_TTL = Duration.ofMinutes(5);

    private final ClientDownloadService downloads;
    private final ObjectStorageService storage;
    private final AuditLogService auditLogService;
    private final RequestIdAccessor requestIdAccessor;
    private final long maxPackageBytes;
    private final String publicBaseUrl;

    @Autowired
    public ClientDownloadAppService(ClientDownloadService downloads,
                                    ObjectStorageService storage,
                                    AuditLogService auditLogService,
                                    RequestIdAccessor requestIdAccessor,
                                    @Value("${dshhub.client-download.max-package-bytes:524288000}") long maxPackageBytes,
                                    @Value("${dshhub.public.base-url:}") String publicBaseUrl) {
        this.downloads = downloads;
        this.storage = storage;
        this.auditLogService = auditLogService;
        this.requestIdAccessor = requestIdAccessor;
        this.maxPackageBytes = maxPackageBytes;
        this.publicBaseUrl = normalizePublicBaseUrl(publicBaseUrl);
    }

    public ClientDownloadAppService(ClientDownloadService downloads,
                                    ObjectStorageService storage,
                                    AuditLogService auditLogService,
                                    RequestIdAccessor requestIdAccessor,
                                    long maxPackageBytes) {
        this(downloads, storage, auditLogService, requestIdAccessor, maxPackageBytes, "");
    }

    /** A downloadable package: presigned URL when the provider supports it, stream otherwise. */
    public record ClientDownloadFile(String fileName,
                                     String contentType,
                                     long sizeBytes,
                                     String presignedUrl,
                                     Supplier<InputStream> content) {
    }

    /** Landing catalogue: display order, one live package per platform, empty platforms dropped. */
    @Transactional(readOnly = true)
    public ClientDownloadCatalogueResponse catalogue() {
        Map<String, ClientDownload> liveByPlatform = new HashMap<>();
        for (ClientDownload release : downloads.listLiveReleases()) {
            liveByPlatform.put(release.getPlatformId(), release);
        }
        List<ClientPlatformDownloadResponse> entries = downloads.listPlatforms().stream()
                .map(platform -> {
                    ClientDownload release = liveByPlatform.get(platform.getId());
                    return release == null ? null : new ClientPlatformDownloadResponse(toResponse(platform), toResponse(release));
                })
                .filter(entry -> entry != null)
                .toList();
        return new ClientDownloadCatalogueResponse(entries);
    }

    /**
     * Anonymous update check for the DSH desktop client. Any version difference from the live
     * package counts as an update; no semver ordering or rollback detection is performed.
     */
    @Transactional(readOnly = true)
    public AppUpdateCheckResponse checkAppUpdate(String platformId, String currentVersion) {
        if (platformId == null || platformId.isBlank() || currentVersion == null || currentVersion.isBlank()) {
            throw new DomainBadRequestException("error.badRequest");
        }
        Optional<ClientDownload> live = downloads.findLiveRelease(platformId);
        if (live.isEmpty()) {
            return new AppUpdateCheckResponse(false, null, null, null, null, null);
        }
        ClientDownload release = live.get();
        String path = FILE_PATH + release.getId() + "/file";
        return new AppUpdateCheckResponse(
                !currentVersion.trim().equals(release.getVersion()),
                release.getVersion(),
                publicBaseUrl.isEmpty() ? path : publicBaseUrl + path,
                release.getSha256(),
                release.getFileName(),
                release.getSizeBytes()
        );
    }

    /** Public links trust deployment configuration only, never request forwarding headers. */
    private static String normalizePublicBaseUrl(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(value.trim());
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                return "";
            }
            return uri.toASCIIString().replaceAll("/+$", "");
        } catch (IllegalArgumentException invalid) {
            return "";
        }
    }

    @Transactional(readOnly = true)
    public AdminClientDownloadsResponse adminOverview() {
        List<ClientPlatformResponse> platforms = downloads.listPlatforms().stream().map(this::toResponse).toList();
        List<ClientReleaseResponse> releases = downloads.listReleases().stream().map(this::toResponse).toList();
        return new AdminClientDownloadsResponse(platforms, releases);
    }

    @Transactional
    public ClientPlatformResponse createPlatform(ClientPlatformCreateRequest request,
                                                 String userId,
                                                 AuditRequestContext auditContext) {
        ClientPlatform platform = downloads.createPlatform(request.id(), request.label(), request.requirement(), userId);
        recordAudit(AuditAction.CLIENT_PLATFORM_CREATE, userId, null, PLATFORM_TARGET, auditContext,
                AuditDetail.of("id", platform.getId()));
        return toResponse(platform);
    }

    @Transactional
    public ClientPlatformResponse updatePlatform(String id,
                                                 ClientPlatformUpdateRequest request,
                                                 String userId,
                                                 AuditRequestContext auditContext) {
        ClientPlatform platform = downloads.updatePlatform(id, request.label(), request.requirement(), userId);
        recordAudit(AuditAction.CLIENT_PLATFORM_UPDATE, userId, null, PLATFORM_TARGET, auditContext, AuditDetail.of("id", id));
        return toResponse(platform);
    }

    @Transactional
    public void deletePlatform(String id, String userId, AuditRequestContext auditContext) {
        downloads.deletePlatform(id);
        recordAudit(AuditAction.CLIENT_PLATFORM_DELETE, userId, null, PLATFORM_TARGET, auditContext, AuditDetail.of("id", id));
    }

    @Transactional
    public List<ClientPlatformResponse> movePlatform(String id,
                                                     ClientPlatformMoveRequest request,
                                                     String userId,
                                                     AuditRequestContext auditContext) {
        List<ClientPlatform> ordered = downloads.movePlatform(id, request.direction());
        recordAudit(AuditAction.CLIENT_PLATFORM_MOVE, userId, null, PLATFORM_TARGET, auditContext,
                AuditDetail.of("id", id, "direction", request.direction()));
        return ordered.stream().map(this::toResponse).toList();
    }

    /**
     * Uploads a package and records it.
     *
     * <p>The object is written first, then the row: a failed insert rolls the transaction back and
     * the catch deletes the orphaned object, so storage and table never disagree about what exists.
     */
    @Transactional
    public ClientReleaseMutationResponse uploadRelease(String platformId,
                                                      String version,
                                                      String releaseNotes,
                                                      Boolean published,
                                                      MultipartFile file,
                                                      String userId,
                                                      AuditRequestContext auditContext) {
        if (file == null || file.isEmpty()) {
            throw new DomainBadRequestException("client.download.release.fileRequired");
        }
        if (file.getSize() > maxPackageBytes) {
            throw new DomainPayloadTooLargeException("client.download.release.fileTooLarge", maxPackageBytes);
        }
        downloads.requirePlatform(platformId);

        String fileName = safeFileName(file.getOriginalFilename());
        String contentType = file.getContentType() == null || file.getContentType().isBlank()
                ? DEFAULT_CONTENT_TYPE
                : file.getContentType();
        String objectKey = objectKey(platformId, version, fileName);
        String sha256 = writeObject(objectKey, file, contentType);

        ClientDownloadService.PublicationOutcome outcome;
        try {
            outcome = downloads.createRelease(new NewClientRelease(
                    platformId,
                    version,
                    fileName,
                    objectKey,
                    contentType,
                    file.getSize(),
                    sha256,
                    releaseNotes,
                    null,
                    Boolean.TRUE.equals(published),
                    userId
            ));
        } catch (RuntimeException failure) {
            deleteObjectQuietly(objectKey);
            throw failure;
        }
        ClientDownload release = outcome.release();
        recordAudit(AuditAction.CLIENT_RELEASE_CREATE, userId, release.getId(), RELEASE_TARGET, auditContext,
                AuditDetail.of("platformId", platformId, "version", release.getVersion()));
        return new ClientReleaseMutationResponse(toResponse(release), outcome.replacedVersion());
    }

    @Transactional
    public ClientReleaseMutationResponse setPublished(long id,
                                                     boolean published,
                                                     String userId,
                                                     AuditRequestContext auditContext) {
        ClientDownloadService.PublicationOutcome outcome = downloads.setPublished(id, published);
        ClientDownload release = outcome.release();
        recordAudit(published ? AuditAction.CLIENT_RELEASE_PUBLISH : AuditAction.CLIENT_RELEASE_UNPUBLISH, userId, id, RELEASE_TARGET,
                auditContext, AuditDetail.of("platformId", release.getPlatformId(), "version", release.getVersion()));
        return new ClientReleaseMutationResponse(toResponse(release), outcome.replacedVersion());
    }

    /** Removes a retired package together with its stored object. */
    @Transactional
    public void deleteRelease(long id, String userId, AuditRequestContext auditContext) {
        ClientDownload release = downloads.deleteRelease(id);
        deleteObjectQuietly(release.getObjectKey());
        recordAudit(AuditAction.CLIENT_RELEASE_DELETE, userId, id, RELEASE_TARGET, auditContext,
                AuditDetail.of("platformId", release.getPlatformId(), "version", release.getVersion()));
    }

    /** Opens the live package for download; retired versions are not downloadable. */
    @Transactional
    public ClientDownloadFile openRelease(long id) {
        ClientDownload release = downloads.requireRelease(id);
        if (!release.isPublished()) {
            throw new DomainNotFoundException("client.download.release.notPublic", release.getVersion());
        }
        if (!storage.exists(release.getObjectKey())) {
            throw new DomainNotFoundException("client.download.release.fileMissing", release.getVersion());
        }
        downloads.recordDownload(id);
        String presignedUrl = storage.generatePresignedUrl(release.getObjectKey(), PRESIGN_TTL, release.getFileName());
        return new ClientDownloadFile(
                release.getFileName(),
                release.getContentType(),
                release.getSizeBytes(),
                presignedUrl,
                () -> storage.getObject(release.getObjectKey())
        );
    }

    private String writeObject(String objectKey, MultipartFile file, String contentType) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = file.getInputStream();
                 java.security.DigestInputStream digesting = new java.security.DigestInputStream(input, digest)) {
                storage.putObject(objectKey, digesting, file.getSize(), contentType);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException failure) {
            throw new StorageAccessException("putObject", objectKey, failure);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required", impossible);
        }
    }

    /**
     * Keeps the stored key free of user input: the operator-visible file name stays in the table,
     * while the key is a random token. That removes any path-traversal or encoding surface from
     * object storage in one move.
     */
    private String objectKey(String platformId, String version, String fileName) {
        String extension = extensionOf(fileName);
        return STORAGE_PREFIX + platformId + "/" + version + "/" + UUID.randomUUID() + extension;
    }

    private String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0 || dot == fileName.length() - 1) {
            return ".bin";
        }
        String extension = fileName.substring(dot);
        return extension.matches("\\.[A-Za-z0-9]{1,12}") ? extension.toLowerCase() : ".bin";
    }

    /** Strips any directory part an upload may carry and rejects names that become empty. */
    private String safeFileName(String original) {
        if (original == null || original.isBlank()) {
            throw new DomainBadRequestException("client.download.release.fileRequired");
        }
        String name = original.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.trim();
        if (name.isEmpty() || name.contains("..")) {
            throw new DomainBadRequestException("client.download.release.fileRequired");
        }
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }

    private void deleteObjectQuietly(String objectKey) {
        try {
            storage.deleteObject(objectKey);
        } catch (RuntimeException ignored) {
            // The row is already gone; a leftover object is reclaimable and must not fail the call.
        }
    }

    private ClientPlatformResponse toResponse(ClientPlatform platform) {
        return new ClientPlatformResponse(
                platform.getId(),
                platform.getLabel(),
                platform.getRequirement(),
                platform.getSortOrder()
        );
    }

    private ClientReleaseResponse toResponse(ClientDownload release) {
        return new ClientReleaseResponse(
                release.getId(),
                release.getPlatformId(),
                release.getVersion(),
                release.getFileName(),
                release.getSizeBytes(),
                release.getSha256(),
                release.getReleasedAt(),
                release.getReleaseNotes(),
                release.isPublished(),
                release.getDownloadCount(),
                FILE_PATH + release.getId() + "/file"
        );
    }

    private void recordAudit(AuditAction action,
                             String userId,
                             Long targetId,
                             String targetType,
                             AuditRequestContext auditContext,
                             String detailJson) {
        auditLogService.record(
                userId,
                action,
                targetType,
                targetId,
                requestIdAccessor.current(),
                auditContext != null ? auditContext.clientIp() : null,
                auditContext != null ? auditContext.userAgent() : null,
                detailJson
        );
    }
}
