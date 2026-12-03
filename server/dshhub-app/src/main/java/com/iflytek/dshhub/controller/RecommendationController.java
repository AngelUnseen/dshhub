package com.iflytek.dshhub.controller;
import com.iflytek.dshhub.dto.*;
import io.swagger.v3.oas.annotations.Operation;
import com.iflytek.dshhub.service.RecommendationService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 公开推荐内容控制器。
 */
@RestController
@RequestMapping("/api/v1/site-recommendations")
public class RecommendationController extends BaseApiController {
    private final RecommendationService service;
    /**
     * 创建公开推荐内容控制器。
     */
    public RecommendationController(RecommendationService service, ApiResponseFactory responses) { super(responses); this.service = service; }
    /**
     * 获取当前推荐内容。
     */
    @GetMapping
    @Operation(operationId = "getSiteRecommendations", summary = "Read published homepage recommendations")
    public ResponseEntity<ApiResponse<RecommendationPublicResponse>> current() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", service.published()));
    }
    /**
     * 获取推荐专题。
     */
    @GetMapping("/topics/{topicId}")
    @Operation(operationId = "getRecommendationTopic", summary = "Read an available published collection")
    public ResponseEntity<ApiResponse<RecommendationTopicResponse>> topic(@PathVariable String topicId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ok("response.success.read", service.topic(topicId)));
    }
}
