package com.scb.dshhub.dto.dshaudit;

import java.util.List;

/** 附件清单（#9）：只读 ZIP 中央目录，不解压正文。 */
public record DshAttachmentListResponse(
        List<Item> items,
        boolean attachmentsMissing,
        long total,
        int page,
        int size
) {
    public record Item(
            String entryPath,
            String kind,
            String fileName,
            String mediaType,
            long sizeBytes,
            String sha256
    ) {}
}
