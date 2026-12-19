package com.scb.dshhub.controller;

import com.scb.dshhub.auth.device.DeviceAuthService;
import com.scb.dshhub.auth.device.DeviceCodeResponse;
import com.scb.dshhub.auth.device.DeviceTokenResponse;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 设备授权控制器。
 */
@RestController
@RequestMapping("/api/v1/auth/device")
public class DeviceAuthController extends BaseApiController {

    private final DeviceAuthService deviceAuthService;

    /**
     * 创建设备授权控制器。
     */
    public DeviceAuthController(ApiResponseFactory responseFactory, DeviceAuthService deviceAuthService) {
        super(responseFactory);
        this.deviceAuthService = deviceAuthService;
    }

    /**
     * 申请设备码。
     */
    @PostMapping("/code")
    public ApiResponse<DeviceCodeResponse> requestDeviceCode() {
        return ok("response.success.created", deviceAuthService.generateDeviceCode());
    }

    /**
     * 轮询设备令牌。
     */
    @PostMapping("/token")
    public ApiResponse<DeviceTokenResponse> pollToken(@RequestBody TokenRequest request) {
        return ok("response.success.read", deviceAuthService.pollToken(request.deviceCode()));
    }

    public record TokenRequest(String deviceCode) {}
}
