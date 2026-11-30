package com.iflytek.dshhub.dto.cli;

import java.util.List;

public record CliSearchResponse(List<CliSearchItemResponse> items, long total, int limit) {}
