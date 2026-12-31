package com.scb.dshhub.dto.dshaudit;

/** DSH sessionStats 口径（读时投影，不落库）。 */
public record DshSessionStatsResponse(
        long turns,
        long steps,
        long llmMs,
        long toolMs,
        long ttftMs,
        long ttftSteps,
        long decodeMs,
        long decodeTokens
) {}
