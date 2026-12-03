package com.iflytek.dshhub.controller.portal;

import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.controller.BaseApiController;
import com.iflytek.dshhub.domain.namespace.NamespaceRole;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.SkillAvatarDecisionRequest;
import com.iflytek.dshhub.dto.SkillAvatarReasonRequest;
import com.iflytek.dshhub.dto.SkillAvatarStatusResponse;
import com.iflytek.dshhub.service.AuditRequestContext;
import com.iflytek.dshhub.service.SkillAvatarAppService;
import com.iflytek.dshhub.service.SkillAvatarUploadService;
import com.iflytek.dshhub.dto.SkillAvatarUploadResponse;
import com.iflytek.dshhub.dto.SkillAvatarSubmitRequest;
import com.iflytek.dshhub.ratelimit.RateLimit;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 技能头像管理与审核控制器。
 */
@RestController
@RequestMapping({"/api/v1/skills", "/api/web/skills"})
public class SkillAvatarController extends BaseApiController {
    private final SkillAvatarAppService service;
    private final SkillAvatarUploadService uploads;

    /**
     * 创建技能头像管理与审核控制器。
     */
    public SkillAvatarController(SkillAvatarAppService service, SkillAvatarUploadService uploads, ApiResponseFactory responses) {
        super(responses);
        this.service = service;
        this.uploads = uploads;
    }

    /**
     * 上传技能头像。
     */
    @PostMapping(value = "/avatar-uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RateLimit(category = "publish", authenticated = 10, anonymous = 0)
    public ApiResponse<SkillAvatarUploadResponse> upload(@RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal PlatformPrincipal principal) throws IOException {
        if (file.getSize() < 1 || file.getSize() > com.iflytek.dshhub.service.SkillAvatarImageProcessor.MAX_BYTES) {
            throw new DomainBadRequestException("error.skill.avatar.invalidImage");
        }
        return ok("response.success.created", uploads.upload(userId(principal), file.getBytes()));
    }

    /**
     * 预览上传的头像。
     */
    @GetMapping("/avatar-uploads/{uploadId}/image")
    public ResponseEntity<InputStreamResource> uploadPreview(@PathVariable String uploadId,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return png(uploads.preview(uploadId, userId(principal)));
    }

    /**
     * 提交已上传的头像。
     */
    @PostMapping(value = "/{namespace}/{slug}/avatar", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<SkillAvatarStatusResponse> submitUpload(@PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody SkillAvatarSubmitRequest input, @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        return ok("response.success.created", uploads.submit(namespace, slug, userId(principal), input.uploadId(),
                AuditRequestContext.from(request)));
    }

    /**
     * 获取当前头像。
     */
    @GetMapping("/{namespace}/{slug}/avatar")
    public ResponseEntity<InputStreamResource> current(@PathVariable String namespace, @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        InputStream image = service.readActive(namespace, slug, userId(principal), roles, platformRoles(principal));
        return png(image);
    }

    /**
     * 提交头像。
     */
    @PostMapping(value = "/{namespace}/{slug}/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<SkillAvatarStatusResponse> submit(@PathVariable String namespace, @PathVariable String slug,
            @RequestParam("file") MultipartFile file, @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest httpRequest) throws IOException {
        if (file.getSize() < 1 || file.getSize() > com.iflytek.dshhub.service.SkillAvatarImageProcessor.MAX_BYTES) {
            throw new DomainBadRequestException("error.skill.avatar.invalidImage");
        }
        AuditRequestContext context = AuditRequestContext.from(httpRequest);
        SkillAvatarStatusResponse created = service.submit(namespace, slug, userId(principal), file.getBytes(), context);
        if ("PENDING".equals(created.machineStatus()) && "PENDING".equals(created.candidateStatus())) {
            return ok("response.success.created", service.processMachine(created.candidateId(), context));
        }
        return ok("response.success.created", created);
    }

    /**
     * 获取头像审核状态。
     */
    @GetMapping("/{namespace}/{slug}/avatar/status")
    public ApiResponse<SkillAvatarStatusResponse> status(@PathVariable String namespace, @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal) {
        return ok("response.success.read", service.ownerStatus(namespace, slug, userId(principal)));
    }

    /**
     * 获取待审头像。
     */
    @GetMapping("/{namespace}/{slug}/avatar/candidates/{candidateId}/image")
    public ResponseEntity<InputStreamResource> candidate(@PathVariable String namespace, @PathVariable String slug,
            @PathVariable long candidateId, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        return png(service.readCandidate(namespace, slug, candidateId, userId(principal), roles, platformRoles(principal)));
    }

    /**
     * 提交头像申诉。
     */
    @PostMapping("/{namespace}/{slug}/avatar/candidates/{candidateId}/appeal")
    public ApiResponse<SkillAvatarStatusResponse> appeal(@PathVariable String namespace, @PathVariable String slug,
            @PathVariable long candidateId, @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        return ok("response.success.updated", service.appeal(namespace, slug, candidateId,
                userId(principal), AuditRequestContext.from(request)));
    }

    /**
     * 重试头像审核。
     */
    @PostMapping("/{namespace}/{slug}/avatar/candidates/{candidateId}/retry")
    public ApiResponse<SkillAvatarStatusResponse> retry(@PathVariable String namespace, @PathVariable String slug,
            @PathVariable long candidateId, @AuthenticationPrincipal PlatformPrincipal principal,
            HttpServletRequest request) {
        service.requireCurrentOwnerCandidate(namespace, slug, candidateId, userId(principal));
        return ok("response.success.updated", service.processMachine(candidateId, AuditRequestContext.from(request)));
    }

    /**
     * 查询头像审核队列。
     */
    @Deprecated
    public ApiResponse<List<SkillAvatarStatusResponse>> queue(
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles) {
        return ok("response.success.read", service.reviewQueue(userId(principal), roles, platformRoles(principal)));
    }

    /**
     * 提交头像审核决定。
     */
    @Deprecated
    public ApiResponse<SkillAvatarStatusResponse> decide(@PathVariable String namespace, @PathVariable String slug,
            @PathVariable long candidateId, @Valid @RequestBody SkillAvatarDecisionRequest decision,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        return ok("response.success.updated", service.decide(namespace, slug, candidateId,
                decision.approved(), decision.reason(), userId(principal), roles, platformRoles(principal),
                AuditRequestContext.from(request)));
    }

    /**
     * 删除头像。
     */
    @DeleteMapping("/{namespace}/{slug}/avatar")
    public ApiResponse<Void> delete(@PathVariable String namespace, @PathVariable String slug,
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        service.remove(namespace, slug, userId(principal), false, null, roles, platformRoles(principal),
                AuditRequestContext.from(request));
        return ok("response.success.updated", null);
    }

    /**
     * 下架头像。
     */
    @PostMapping("/{namespace}/{slug}/avatar/takedown")
    public ApiResponse<Void> takedown(@PathVariable String namespace, @PathVariable String slug,
            @Valid @RequestBody SkillAvatarReasonRequest input, @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestAttribute(value = "userNsRoles", required = false) Map<Long, NamespaceRole> roles,
            HttpServletRequest request) {
        service.remove(namespace, slug, userId(principal), true, input.reason(), roles, platformRoles(principal),
                AuditRequestContext.from(request));
        return ok("response.success.updated", null);
    }

    /**
     * 构建PNG图片响应。
     */
    private ResponseEntity<InputStreamResource> png(InputStream input) {
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore())
                .body(new InputStreamResource(input));
    }

    /**
     * 获取用户标识。
     */
    private String userId(PlatformPrincipal principal) {
        return principal == null ? null : principal.userId();
    }

    /**
     * 获取平台角色。
     */
    private Set<String> platformRoles(PlatformPrincipal principal) {
        return principal == null || principal.platformRoles() == null ? Set.of() : principal.platformRoles();
    }
}
