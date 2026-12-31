package com.scb.dshhub.service.dshaudit;

import com.scb.dshhub.domain.dshaudit.DshSession;
import com.scb.dshhub.domain.dshaudit.DshSessionRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainConflictException;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.dto.DshArchiveUploadResponse;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.storage.StorageAccessException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 归档上报 #1 的用例编排：临时 ZIP 流式落盘 + SHA-256 → 核心字段提取 → 对象存储写入 →
 * 行锁 upsert → 提交后清理旧对象；DB 失败尽力清理新写入对象。
 */
@Service
public class DshArchiveUploadService {
    private static final Logger log = LoggerFactory.getLogger(DshArchiveUploadService.class);
    private static final Pattern SESSION_ID = Pattern.compile("[A-Za-z0-9._-]{1,160}");
    private static final Pattern USER_ID = Pattern.compile("[A-Za-z0-9._@-]{1,128}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final String STORAGE_PREFIX = "dsh-audit/";
    private static final int MAX_VERSION_LENGTH = 64;
    private static final int MAX_PARSE_ERROR_LENGTH = 512;

    private final DshSessionRepository repository;
    private final ObjectStorageService storage;
    private final DshSessionCoreExtractor extractor;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public DshArchiveUploadService(DshSessionRepository repository,
                                   ObjectStorageService storage,
                                   DshSessionCoreExtractor extractor,
                                   PlatformTransactionManager transactionManager,
                                   Clock clock) {
        this.repository = repository;
        this.storage = storage;
        this.extractor = extractor;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public DshArchiveUploadResponse upload(String userId,
                                           String sessionId,
                                           String expectedSha256,
                                           String clientVersion,
                                           InputStream body) {
        if (sessionId == null || !SESSION_ID.matcher(sessionId).matches()) {
            throw new DomainBadRequestException("error.dshArchive.invalidRequest");
        }
        if (userId == null || !USER_ID.matcher(userId).matches()) {
            throw new DomainBadRequestException("error.dshArchive.invalidRequest");
        }
        if (expectedSha256 == null || !SHA256.matcher(expectedSha256).matches()) {
            throw new DomainBadRequestException("error.dshArchive.sha256Mismatch");
        }
        String version = clientVersion == null || clientVersion.isBlank()
                ? null
                : clientVersion.substring(0, Math.min(clientVersion.length(), MAX_VERSION_LENGTH));

        StagedFile staged = stageBody(body);
        Path stagedPath = staged.path();
        try {
            String actualSha256 = staged.sha256();
            if (!actualSha256.equals(expectedSha256)) {
                throw new DomainBadRequestException("error.dshArchive.sha256Mismatch");
            }
            String objectKey = STORAGE_PREFIX + userId + "/" + sessionId + "/" + actualSha256 + ".zip";
            Optional<DshSession> preExisting = repository.findByUserIdAndSessionId(userId, sessionId);
            if (preExisting.isPresent() && objectKey.equals(preExisting.get().getSessionObjectKey())) {
                return response(preExisting.get(), actualSha256, true);
            }

            DshSessionCoreExtractor.ArchiveCore core = extractor.extract(stagedPath, sessionId);
            Instant receivedAt = clock.instant();
            String parseStatus = core.coreParseFailed() ? DshSession.STATUS_FAILED : DshSession.STATUS_PARSED;
            String parseError = core.coreParseFailed() ? truncate(core.parseError()) : null;

            try (InputStream replay = Files.newInputStream(stagedPath)) {
                storage.putObject(objectKey, replay, Files.size(stagedPath), "application/zip");
            } catch (StorageAccessException e) {
                throw new DomainUnavailableException("error.dshSession.archiveUnavailable");
            } catch (IOException e) {
                throw new DomainUnavailableException("error.dshSession.archiveUnavailable");
            }

            UpsertResult result;
            try {
                result = upsert(userId, sessionId, version, core, objectKey, receivedAt, parseStatus, parseError);
            } catch (RuntimeException e) {
                deleteQuietly(objectKey);
                throw e;
            }
            if (result.oldObjectKey() != null && !result.oldObjectKey().equals(objectKey)) {
                deleteQuietly(result.oldObjectKey());
            }
            return response(result.row(), actualSha256, result.duplicate());
        } finally {
            deleteQuietly(stagedPath);
        }
    }

    private UpsertResult upsert(String userId,
                                String sessionId,
                                String clientVersion,
                                DshSessionCoreExtractor.ArchiveCore core,
                                String objectKey,
                                Instant receivedAt,
                                String parseStatus,
                                String parseError) {
        try {
            return transactionTemplate.execute(status -> doUpsert(
                    userId, sessionId, clientVersion, core, objectKey, receivedAt, parseStatus, parseError));
        } catch (DataIntegrityViolationException conflict) {
            // 首次并发上报同一 (user_id, session_id)：唯一约束胜出者已提交，重新锁定读取即可。
            try {
                return transactionTemplate.execute(status -> doUpsert(
                        userId, sessionId, clientVersion, core, objectKey, receivedAt, parseStatus, parseError));
            } catch (DataIntegrityViolationException stillConflict) {
                throw new DomainConflictException("error.request.conflict");
            }
        }
    }

    private UpsertResult doUpsert(String userId,
                                  String sessionId,
                                  String clientVersion,
                                  DshSessionCoreExtractor.ArchiveCore core,
                                  String objectKey,
                                  Instant receivedAt,
                                  String parseStatus,
                                  String parseError) {
        Optional<DshSession> existing = repository.findForUpdate(userId, sessionId);
        if (existing.isPresent() && objectKey.equals(existing.get().getSessionObjectKey())) {
            return new UpsertResult(existing.get(), true, null);
        }
        DshSession row = existing.orElseGet(() -> new DshSession(userId, sessionId));
        String oldObjectKey = row.getSessionObjectKey();
        row.applyArchive(clientVersion, core.coreParseFailed() ? null : core.title(),
                core.coreParseFailed() ? null : core.firstTurnStartAt(),
                core.coreParseFailed() ? null : core.lastTurnEndAt(),
                core.coreParseFailed() ? 0 : core.totalTokens(),
                objectKey, receivedAt, parseStatus, parseError);
        repository.save(row);
        repository.flush();
        return new UpsertResult(row, false, oldObjectKey);
    }

    private record UpsertResult(DshSession row, boolean duplicate, String oldObjectKey) {}

    private DshArchiveUploadResponse response(DshSession row, String sha256, boolean duplicate) {
        return new DshArchiveUploadResponse(row.getId(), row.getSessionId(), sha256,
                duplicate, row.getParseStatus(), row.getSessionReceivedAt());
    }

    private StagedFile stageBody(InputStream body) {
        try {
            Path staged = Files.createTempFile("dsh-audit-upload-", ".zip");
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                try (OutputStream out = new DigestOutputStream(Files.newOutputStream(staged), digest)) {
                    body.transferTo(out);
                }
                return new StagedFile(staged, HexFormat.of().formatHex(digest.digest()));
            } catch (IOException | RuntimeException | Error e) {
                deleteQuietly(staged);
                throw e;
            }
        } catch (IOException e) {
            throw new DomainUnavailableException("error.dshSession.archiveUnavailable");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JDK", e);
        }
    }

    private String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.substring(0, Math.min(value.length(), MAX_PARSE_ERROR_LENGTH));
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Failed to clean up staged DSH archive {}", path, e);
        }
    }

    private void deleteQuietly(String objectKey) {
        try {
            storage.deleteObject(objectKey);
        } catch (RuntimeException e) {
            log.warn("Failed to clean up DSH archive object {}", objectKey, e);
        }
    }

    private record StagedFile(Path path, String sha256) {}
}
