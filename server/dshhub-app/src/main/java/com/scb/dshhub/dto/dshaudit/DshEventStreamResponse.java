package com.scb.dshhub.dto.dshaudit;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;

/** A single archive snapshot, in sequence order, shared by chat and trajectory. */
public record DshEventStreamResponse(List<DshSessionEvent> events, List<DshAttachmentItem> attachments, boolean attachmentsMissing) {
    public record DshAttachmentItem(String entryPath, String fileName, String mediaType, long sizeBytes) {}
    public record DshSessionEvent(long seq, String type, Instant time, JsonNode data, String surfaceOp) {}
}
