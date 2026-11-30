package com.iflytek.dshhub.domain.event;

/** Requests asynchronous progress for one durable Suite Bundle operation. */
public record SkillSuiteBundleAdvanceRequestedEvent(String operationId) {
}
