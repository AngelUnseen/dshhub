package com.iflytek.dshhub.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record LabelSortOrderUpdateRequest(
        @Valid @NotEmpty List<LabelSortOrderItemRequest> items
) {}
