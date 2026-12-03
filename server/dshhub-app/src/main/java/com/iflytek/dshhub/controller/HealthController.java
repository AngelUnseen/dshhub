package com.iflytek.dshhub.controller;

import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.MessageResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 服务健康检查控制器。
 */
@RestController
@RequestMapping("/api/v1")
public class HealthController extends BaseApiController {

    /**
     * 创建服务健康检查控制器。
     */
    public HealthController(ApiResponseFactory responseFactory) {
        super(responseFactory);
    }

    /**
     * 查询服务存活状态。
     */
    @GetMapping("/health")
    public ApiResponse<MessageResponse> health() {
        return ok("response.success.health", new MessageResponse("UP"));
    }
}
