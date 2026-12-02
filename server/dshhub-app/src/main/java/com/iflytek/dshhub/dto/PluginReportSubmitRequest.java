package com.iflytek.dshhub.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record PluginReportSubmitRequest(
        @NotBlank @Schema(allowableValues = {"misleading", "malicious", "license", "spam", "other"}) String reasonCode,
        @Size(max = 2000) String details,
        @Size(max = 64) String version) {
}
