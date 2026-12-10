package com.scb.dshhub.controller.portal;

import com.scb.dshhub.auth.rbac.PlatformPrincipal;
import com.scb.dshhub.controller.BaseApiController;
import com.scb.dshhub.domain.shared.exception.DomainBadRequestException;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.dto.PluginAvatarUploadResponse;
import com.scb.dshhub.ratelimit.RateLimit;
import com.scb.dshhub.service.SkillAvatarImageProcessor;
import com.scb.dshhub.service.plugin.PluginAvatarUploadService;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 插件头像暂存控制器：发布页选填头像时，先把裁剪结果放进私有暂存。
 *
 * <p>与技能头像的 {@code /skills/avatar-uploads} 同形同口径（2 MB、1024 方图、PNG/JPEG、
 * 上传者独占预览），区别只在路径与最终消费方：插件侧由发布受理消费，不进入任何审核队列。
 */
@RestController
@RequestMapping({"/api/v1/plugins", "/api/web/plugins"})
public class PluginAvatarController extends BaseApiController {

    private final PluginAvatarUploadService uploads;

    public PluginAvatarController(PluginAvatarUploadService uploads, ApiResponseFactory responses) {
        super(responses);
        this.uploads = uploads;
    }

    /** 暂存一张头像；受理前只有上传者能看回显。 */
    @PostMapping(value = "/avatar-uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<PluginAvatarUploadResponse> upload(@RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal PlatformPrincipal principal) throws IOException {
        requiredLogin(principal);
        if (file.getSize() < 1 || file.getSize() > SkillAvatarImageProcessor.MAX_BYTES) {
            throw new DomainBadRequestException("error.plugin.avatar.invalidImage");
        }
        return ok("response.success.created", uploads.upload(principal.userId(), file.getBytes()));
    }

    /** 预览暂存图：只有上传者本人可读，与技能侧一致。 */
    @GetMapping("/avatar-uploads/{uploadId}/image")
    public ResponseEntity<InputStreamResource> preview(@PathVariable String uploadId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        requiredLogin(principal);
        InputStream image = uploads.preview(uploadId, principal.userId());
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.noStore())
                .body(new InputStreamResource(image));
    }
}
