package com.scb.dshhub.service.dshaudit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scb.dshhub.domain.dshaudit.DshSession;
import com.scb.dshhub.domain.dshaudit.DshSessionRepository;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainUnavailableException;
import com.scb.dshhub.dto.DshArchiveUploadResponse;
import com.scb.dshhub.storage.ObjectStorageService;
import com.scb.dshhub.storage.StorageAccessException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class DshArchiveUploadServiceTest {

    private static final String USER_ID = "user-1";
    private static final String SESSION_ID = "sess-1";
    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    private DshSessionRepository repository;
    private ObjectStorageService storage;
    private DshArchiveUploadService service;

    @BeforeEach
    void setUp() {
        repository = mock(DshSessionRepository.class);
        storage = mock(ObjectStorageService.class);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        service = new DshArchiveUploadService(repository, storage,
                new DshSessionCoreExtractor(new com.fasterxml.jackson.databind.ObjectMapper()),
                transactionManager, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void shouldUploadValidArchiveAndWriteToCos() throws Exception {
        byte[] zip = validZip();
        String sha256 = sha256(zip);
        when(repository.findByUserIdAndSessionId(USER_ID, SESSION_ID)).thenReturn(Optional.empty());
        when(repository.findForUpdate(USER_ID, SESSION_ID)).thenReturn(Optional.empty());

        var response = service.upload(USER_ID, SESSION_ID, sha256, "0.2.2-rc.5", new ByteArrayInputStream(zip));

        String key = "dsh-audit/user-1/sess-1/" + sha256 + ".zip";
        ArgumentCaptor<DshSession> saved = ArgumentCaptor.forClass(DshSession.class);
        verify(storage).putObject(eq(key), any(), eq((long) zip.length), eq("application/zip"));
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getTitle()).isEqualTo("修复登录 401");
        assertThat(saved.getValue().getFirstTurnStartAt()).isEqualTo(Instant.ofEpochMilli(1766881921000L));
        assertThat(saved.getValue().getLastTurnEndAt()).isEqualTo(Instant.ofEpochMilli(1766881926000L));
        assertThat(saved.getValue().getTotalTokens()).isEqualTo(15110);
        assertThat(saved.getValue().getDshApplicationVersion()).isEqualTo("0.2.2-rc.5");
        assertThat(saved.getValue().getSessionObjectKey()).isEqualTo(key);
        assertThat(saved.getValue().getSessionReceivedAt()).isEqualTo(NOW);
        assertThat(saved.getValue().getParseStatus()).isEqualTo(DshSession.STATUS_PARSED);
        assertThat(response.sessionId()).isEqualTo(SESSION_ID);
        assertThat(response.sha256()).isEqualTo(sha256);
        assertThat(response.duplicate()).isFalse();
        assertThat(response.parseStatus()).isEqualTo(DshSession.STATUS_PARSED);
        assertThat(response.receivedAt()).isEqualTo(NOW);
    }

    @Test
    void shouldReturnDuplicateWithoutRewriteWhenSameKey() throws Exception {
        byte[] zip = validZip();
        String sha256 = sha256(zip);
        String key = "dsh-audit/user-1/sess-1/" + sha256 + ".zip";
        DshSession existing = new DshSession(USER_ID, SESSION_ID);
        existing.applyArchive("0.2.2-rc.5", "旧标题", Instant.ofEpochMilli(1766881920000L),
                Instant.ofEpochMilli(1766881921000L), 100, key, NOW.minusSeconds(60),
                DshSession.STATUS_FAILED, "earlier failure");
        when(repository.findByUserIdAndSessionId(USER_ID, SESSION_ID)).thenReturn(Optional.of(existing));

        var response = service.upload(USER_ID, SESSION_ID, sha256, "0.2.2-rc.5", new ByteArrayInputStream(zip));

        assertThat(response.duplicate()).isTrue();
        assertThat(response.parseStatus()).isEqualTo(DshSession.STATUS_FAILED);
        verify(storage, never()).putObject(anyString(), any(), anyLong(), anyString());
        verify(repository, never()).save(any());
    }

    @Test
    void shouldRejectSha256MismatchBeforeStorageWrite() {
        byte[] zip = validZip();

        assertThatThrownBy(() -> service.upload(USER_ID, SESSION_ID, "0".repeat(64), null,
                new ByteArrayInputStream(zip)))
                .isInstanceOf(DomainBadRequestException.class)
                .extracting("messageCode").isEqualTo("error.dshArchive.sha256Mismatch");
        verify(storage, never()).putObject(anyString(), any(), anyLong(), anyString());
        verify(repository, never()).save(any());
    }

    @Test
    void shouldRejectInvalidSessionId() {
        assertThatThrownBy(() -> service.upload(USER_ID, "../evil", "0".repeat(64), null,
                new ByteArrayInputStream(new byte[0])))
                .isInstanceOf(DomainBadRequestException.class)
                .extracting("messageCode").isEqualTo("error.dshArchive.invalidRequest");
    }

    @Test
    void shouldWrapStorageFailureAsArchiveUnavailable() throws Exception {
        byte[] zip = validZip();
        String sha256 = sha256(zip);
        when(repository.findByUserIdAndSessionId(USER_ID, SESSION_ID)).thenReturn(Optional.empty());
        doThrow(new StorageAccessException("putObject", "key", new IOException("cos down")))
                .when(storage).putObject(anyString(), any(), anyLong(), anyString());

        assertThatThrownBy(() -> service.upload(USER_ID, SESSION_ID, sha256, null, new ByteArrayInputStream(zip)))
                .isInstanceOf(DomainUnavailableException.class)
                .extracting("messageCode").isEqualTo("error.dshSession.archiveUnavailable");
        verify(repository, never()).save(any());
    }

    @Test
    void shouldKeepFailedRowWhenEventLinesUnparseable() throws Exception {
        byte[] zip = zipWithLog(String.join("\n",
                "{\"type\":\"session\",\"version\":4,\"id\":\"sess-1\",\"createdAt\":1766881920000}",
                "{broken one",
                "{broken two"));
        String sha256 = sha256(zip);
        when(repository.findByUserIdAndSessionId(USER_ID, SESSION_ID)).thenReturn(Optional.empty());
        when(repository.findForUpdate(USER_ID, SESSION_ID)).thenReturn(Optional.empty());

        var response = service.upload(USER_ID, SESSION_ID, sha256, "0.2.2-rc.5", new ByteArrayInputStream(zip));

        ArgumentCaptor<DshSession> saved = ArgumentCaptor.forClass(DshSession.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getParseStatus()).isEqualTo(DshSession.STATUS_FAILED);
        assertThat(saved.getValue().getParseError()).isNotBlank();
        assertThat(saved.getValue().getSessionObjectKey()).isEqualTo("dsh-audit/user-1/sess-1/" + sha256 + ".zip");
        assertThat(saved.getValue().getFirstTurnStartAt()).isNull();
        assertThat(saved.getValue().getTitle()).isNull();
        assertThat(saved.getValue().getLastTurnEndAt()).isNull();
        assertThat(saved.getValue().getTotalTokens()).isZero();
        assertThat(response.parseStatus()).isEqualTo(DshSession.STATUS_FAILED);
    }

    @Test
    void shouldDeleteOldObjectAfterSuccessfulReplacement() throws Exception {
        byte[] zip = validZip();
        String sha256 = sha256(zip);
        String oldKey = "dsh-audit/user-1/sess-1/" + "a".repeat(64) + ".zip";
        DshSession existing = new DshSession(USER_ID, SESSION_ID);
        existing.applyArchive(null, "旧标题", null, null, 0, oldKey, NOW.minusSeconds(600),
                DshSession.STATUS_PARSED, null);
        when(repository.findByUserIdAndSessionId(USER_ID, SESSION_ID)).thenReturn(Optional.of(existing));
        when(repository.findForUpdate(USER_ID, SESSION_ID)).thenReturn(Optional.of(existing));

        service.upload(USER_ID, SESSION_ID, sha256, null, new ByteArrayInputStream(zip));

        verify(storage).deleteObject(oldKey);
        verify(repository).save(existing);
    }

    @Test
    void shouldCleanupNewObjectWhenDatabaseWriteFails() throws Exception {
        byte[] zip = validZip();
        String sha256 = sha256(zip);
        String newKey = "dsh-audit/user-1/sess-1/" + sha256 + ".zip";
        String oldKey = "dsh-audit/user-1/sess-1/" + "b".repeat(64) + ".zip";
        DshSession existing = new DshSession(USER_ID, SESSION_ID);
        existing.applyArchive(null, null, null, null, 0, oldKey, NOW.minusSeconds(600),
                DshSession.STATUS_PARSED, null);
        when(repository.findByUserIdAndSessionId(USER_ID, SESSION_ID)).thenReturn(Optional.of(existing));
        when(repository.findForUpdate(USER_ID, SESSION_ID)).thenReturn(Optional.of(existing));
        doThrow(new IllegalStateException("db down")).when(repository).save(any());

        assertThatThrownBy(() -> service.upload(USER_ID, SESSION_ID, sha256, null, new ByteArrayInputStream(zip)))
                .isInstanceOf(IllegalStateException.class);
        verify(storage).deleteObject(newKey);
        verify(storage, never()).deleteObject(oldKey);
    }

    private byte[] validZip() {
        return zipWithLog(String.join("\n",
                "{\"type\":\"session\",\"version\":4,\"id\":\"sess-1\",\"createdAt\":1766881920000}",
                "{\"type\":\"turn/start\",\"seq\":1,\"time\":1766881921000,\"data\":{}}",
                "{\"type\":\"assistant/message\",\"seq\":2,\"time\":1766881922000,\"data\":{\"usage\":{\"inputTokens\":900,\"outputTokens\":100,\"cacheReadTokens\":14000,\"cacheWriteTokens\":50}}}",
                "{\"type\":\"session/title\",\"seq\":3,\"time\":1766881923000,\"data\":{\"title\":\"修复登录问题\"}}",
                "{\"type\":\"session/title\",\"seq\":4,\"time\":1766881924000,\"data\":{\"title\":\"修复登录 401\"}}",
                "{\"type\":\"assistant/message\",\"seq\":5,\"time\":1766881925000,\"data\":{\"usage\":{\"inputTokens\":10,\"outputTokens\":20,\"cacheReadTokens\":30,\"cacheWriteTokens\":0}}}",
                "{\"type\":\"turn/end\",\"seq\":6,\"time\":1766881926000,\"data\":{}}"));
    }

    private byte[] zipWithLog(String log) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry("session.v4.jsonl"));
            out.write(log.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return bytes.toByteArray();
    }

    private String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
