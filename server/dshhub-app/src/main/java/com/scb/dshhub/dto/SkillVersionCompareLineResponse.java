package com.scb.dshhub.dto;

public record SkillVersionCompareLineResponse(
        String type,
        String content,
        Integer oldLineNumber,
        Integer newLineNumber
) {}
