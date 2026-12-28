package com.scb.dshhub.dto.dshaudit;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 附件清单（#9）：只读 ZIP 中央目录，不解压正文。 */
public record DshAttachmentListResponse(
        List<Item> items,
        boolean attachmentsMissing,
        long total,
        int page,
        int size
) {
    @Schema(name = "DshAttachmentItem")
    public record Item(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            String entryPath,
            String kind,
            String fileName,
            String mediaType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            long sizeBytes,
            String sha256
    ) {}
}
