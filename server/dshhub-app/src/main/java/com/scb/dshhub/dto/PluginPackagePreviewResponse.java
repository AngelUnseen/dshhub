package com.scb.dshhub.dto;

/** Package defaults only: preview never creates a plugin or changes its files. */
public record PluginPackagePreviewResponse(String name,
                                           String displayName,
                                           String description,
                                           String shortDescription,
                                           String overview,
                                           String version) {
}
