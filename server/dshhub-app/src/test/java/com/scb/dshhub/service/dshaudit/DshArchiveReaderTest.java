package com.scb.dshhub.service.dshaudit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.domain.shared.exception.DomainNotFoundException;
import com.scb.dshhub.domain.shared.exception.DomainUnprocessableEntityException;
import com.scb.dshhub.storage.ObjectStorageService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

class DshArchiveReaderTest {

    private static final String KEY = "dsh-audit/u1/sess-1/abc.zip";
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void cachesParsedSessionByKeyUntilInvalidated() {
        ObjectStorageService storage = mock(ObjectStorageService.class);
        when(storage.exists(KEY)).thenReturn(true);
        when(storage.getObject(KEY)).thenAnswer(invocation ->
                new ByteArrayInputStream(validZip()));
        DshArchiveReader reader = new DshArchiveReader(storage, mapper);
        try {
            DshArchiveReader.ParsedSession first = reader.read(KEY);
            DshArchiveReader.ParsedSession second = reader.read(KEY);
            assertThat(first).isSameAs(second);
            assertThat(first.sessionId()).isEqualTo("sess-1");
            assertThat(first.events()).hasSize(1);
            verify(storage, times(1)).getObject(KEY);

            reader.invalidate(KEY);
            reader.read(KEY);
            verify(storage, times(2)).getObject(KEY);
        } finally {
            reader.shutdown();
        }
    }

    @Test
    void listsAttachmentsAndExtractsOnlyAllowedEntryPaths() {
        ObjectStorageService storage = mock(ObjectStorageService.class);
        when(storage.exists(KEY)).thenReturn(true);
        when(storage.getObject(KEY)).thenAnswer(invocation ->
                new ByteArrayInputStream(validZip()));
        DshArchiveReader reader = new DshArchiveReader(storage, mapper);
        try {
            var list = reader.read(KEY);
            assertThat(list.attachmentsMissing()).isTrue();
            assertThat(list.attachments()).extracting(item -> item.entryPath())
                    .containsExactly("media/img.png", "files/notes.txt");

            try (DshArchiveReader.AttachmentStream attachment =
                         reader.extractAttachment(KEY, "files/notes.txt")) {
                assertThat(new String(attachment.open().readAllBytes(), StandardCharsets.UTF_8))
                        .isEqualTo("hello notes");
                assertThat(attachment.mediaType()).isEqualTo("text/plain");
            }
            try (var fake = reader.extractAttachment(KEY, "media/img.png")) {
                assertThat(fake.isImage()).isFalse();
            }
            try (var live = reader.extractAttachment(KEY, "files/notes.txt")) {
                reader.invalidate(KEY);
                assertThat(live.open().readAllBytes()).isEqualTo("hello notes".getBytes(StandardCharsets.UTF_8));
            }
            verify(storage, times(1)).getObject(KEY);
            assertThatThrownBy(() -> reader.extractAttachment(KEY, "../etc/passwd"))
                    .isInstanceOf(DomainBadRequestException.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            reader.shutdown();
        }
    }

    @Test
    void mapsMissingObjectTo404AndCorruptZipTo422() {
        ObjectStorageService storage = mock(ObjectStorageService.class);
        when(storage.exists("missing")).thenReturn(false);
        when(storage.exists("corrupt")).thenReturn(true);
        when(storage.getObject("corrupt")).thenReturn(new ByteArrayInputStream("not a zip".getBytes(StandardCharsets.UTF_8)));
        DshArchiveReader reader = new DshArchiveReader(storage, mapper);
        try {
            assertThatThrownBy(() -> reader.read("missing"))
                    .isInstanceOf(DomainNotFoundException.class);
            assertThatThrownBy(() -> reader.read("corrupt"))
                    .isInstanceOf(DomainUnprocessableEntityException.class);
        } finally {
            reader.shutdown();
        }
    }

    @Test
    void wholeStreamPreservesCommandsAndUnknownEventsAcrossTurnBoundaries() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("session.v4.jsonl"));
            zip.write("""
                    {"type":"session","version":4,"id":"sess-1","createdAt":1700000000000}
                    {"seq":2,"surfaceOp":{"startSeq":1,"endSeq":1,"extra":"ignored"},"type":"command/done","data":{"commandId":"a","kind":"success"}}
                    {"seq":1,"type":"command/run","data":{"commandId":"a","name":"compact"}}
                    {"seq":3,"type":"future/event","surfaceOp":"append","data":{"nested":[{"apiKey":"example-value"}]}}
                    """.getBytes(StandardCharsets.UTF_8));
            for (int turn = 1; turn <= 25; turn++) {
                zip.write(("{\"seq\":" + (turn + 3) + ",\"type\":\"turn/start\",\"data\":{\"turn\":" + turn + "}}\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
        }
        ObjectStorageService storage = mock(ObjectStorageService.class);
        when(storage.exists(KEY)).thenReturn(true);
        when(storage.getObject(KEY)).thenReturn(new ByteArrayInputStream(bytes.toByteArray()));
        var reader = new DshArchiveReader(storage, mapper);
        try {
            var events = new DshSessionProjector(new DshAuditRedactor()).eventStream(reader.read(KEY)).events();
            assertThat(events).hasSize(28);
            assertThat(events.get(0).type()).isEqualTo("command/run");
            assertThat(events.get(1).data().path("commandId").asText()).isEqualTo("a");
            assertThat(events.get(1).surfaceOp()).isEqualTo("{\"startSeq\":1,\"endSeq\":1}");
            assertThat(events.get(2).surfaceOp()).isEqualTo("append");
            assertThat(events.get(2).data().at("/nested/0/apiKey").asText()).isEqualTo(DshAuditRedactor.MASK);
            assertThat(events.get(27).data().path("turn").asInt()).isEqualTo(25);
        } finally {
            reader.shutdown();
        }
    }

    private byte[] validZip() {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("session.v4.jsonl"));
            zip.write(("""
                    {"type":"session","version":4,"id":"sess-1","createdAt":1700000000000}
                    {"seq":1,"type":"turn/start","time":1700000000100,"data":{"turn":1}}
                    """).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("media/img.png"));
            zip.write(new byte[] {1, 2, 3});
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("files/notes.txt"));
            zip.write("hello notes".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("attachments-missing.txt"));
            zip.closeEntry();
            zip.finish();
            return bytes.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
