package com.iflytek.dshhub.controller.authoring;

import com.iflytek.dshhub.domain.authoring.service.ValidationRunService;
import com.iflytek.dshhub.domain.authoring.validation.ValidationRun;
import com.iflytek.dshhub.service.authoring.ValidationEventBroadcaster;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 技能校验事件流控制器。
 */
@Tag(name = "Skill authoring")
@RestController
@RequestMapping({"/api/v1/authoring", "/api/web/authoring"})
public class ValidationStreamController {

    private final ValidationRunService runService;
    private final ValidationEventBroadcaster broadcaster;

    /**
     * 创建技能校验事件流控制器。
     */
    public ValidationStreamController(ValidationRunService runService,
                                      ValidationEventBroadcaster broadcaster) {
        this.runService = runService;
        this.broadcaster = broadcaster;
    }

    /**
     * 订阅校验事件流。
     */
    @Operation(operationId = "streamValidationEvents",
            summary = "Stream run events over SSE; resumes from Last-Event-ID")
    @GetMapping(value = "/runs/{runId}/events/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(@PathVariable Long runId,
                                   @RequestParam(value = "afterSeq", required = false) Integer afterSeq,
                                   @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
                                   @RequestAttribute("userId") String userId,
                                   @RequestAttribute(value = "platformRoles", required = false)
                                   Set<String> platformRoles) {
        ValidationRun run = runService.getOwnedRun(runId, userId, platformRoles);
        int lastSeq = resolveCursor(afterSeq, lastEventId);
        return broadcaster.subscribe(run.getId(), lastSeq,
                () -> runService.listEvents(run.getId(), lastSeq));
    }

    /**
     * 解析事件游标。
     */
    private int resolveCursor(Integer afterSeq, String lastEventId) {
        int fromParam = afterSeq == null ? 0 : Math.max(0, afterSeq);
        int fromHeader = 0;
        if (lastEventId != null && !lastEventId.isBlank()) {
            try {
                fromHeader = Math.max(0, Integer.parseInt(lastEventId.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return Math.max(fromParam, fromHeader);
    }
}
