package com.scb.dshhub.dto;

/** Current version-owned scan, review and publication progress. */
public record PluginVersionProgressResponse(Long versionId, String status, int scanAttempt,
                                            String scanVerdict, boolean scanWaived,
                                            int publishAttempt, String publishError) { }
