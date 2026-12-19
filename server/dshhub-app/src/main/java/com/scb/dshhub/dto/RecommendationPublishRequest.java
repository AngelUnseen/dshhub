package com.scb.dshhub.dto;
import jakarta.validation.constraints.Min;
public record RecommendationPublishRequest(@Min(0) long version) {}
