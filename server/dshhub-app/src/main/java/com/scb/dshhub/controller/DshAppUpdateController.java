package com.scb.dshhub.controller;

import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.AppUpdateCheckResponse;
import com.scb.dshhub.service.ClientDownloadAppService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 匿名更新检查入口：DSH 客户端按平台标识与当前版本询问是否已上架新包。
 */
@RestController
@RequestMapping("/api/v1/dsh/app")
public class DshAppUpdateController extends BaseApiController {

    private final ClientDownloadAppService clientDownloads;

    public DshAppUpdateController(ClientDownloadAppService clientDownloads,
                                  ApiResponseFactory responseFactory) {
        super(responseFactory);
        this.clientDownloads = clientDownloads;
    }

    @GetMapping("/update/check")
    public ApiResponse<AppUpdateCheckResponse> checkUpdate(
            @RequestParam("platformId") String platformId,
            @RequestParam("currentVersion") String currentVersion) {
        return ok("response.success.read", clientDownloads.checkAppUpdate(platformId, currentVersion));
    }
}
