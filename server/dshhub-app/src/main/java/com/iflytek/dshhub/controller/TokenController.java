package com.iflytek.dshhub.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.iflytek.dshhub.auth.entity.ApiToken;
import com.iflytek.dshhub.auth.rbac.PlatformPrincipal;
import com.iflytek.dshhub.auth.token.ApiTokenScopeService;
import com.iflytek.dshhub.auth.token.ApiTokenService;
import com.iflytek.dshhub.auth.token.TokenListStatus;
import com.iflytek.dshhub.auth.token.ApiTokenScopes;
import com.iflytek.dshhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.dshhub.dto.ApiResponse;
import com.iflytek.dshhub.dto.ApiResponseFactory;
import com.iflytek.dshhub.dto.PageResponse;
import com.iflytek.dshhub.dto.TokenCreateRequest;
import com.iflytek.dshhub.dto.TokenCreateResponse;
import com.iflytek.dshhub.dto.TokenExpirationUpdateRequest;
import com.iflytek.dshhub.dto.TokenSummaryResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

/**
 * 个人 API 令牌管理控制器。
 */
@RestController
@RequestMapping("/api/v1/tokens")
public class TokenController extends BaseApiController {

    private final ApiTokenService apiTokenService;
    private final ObjectMapper objectMapper;
    private final ApiTokenScopeService scopeService;

    /**
     * 创建个人 API 令牌管理控制器。
     */
    public TokenController(ApiTokenService apiTokenService, ApiResponseFactory responseFactory,
                           ObjectMapper objectMapper, ApiTokenScopeService scopeService) {
        super(responseFactory);
        this.apiTokenService = apiTokenService;
        this.objectMapper = objectMapper;
        this.scopeService = scopeService;
    }

    /**
     * 创建令牌。
     */
    @PostMapping
    public ApiResponse<TokenCreateResponse> create(
            @AuthenticationPrincipal PlatformPrincipal principal,
            @Valid @RequestBody TokenCreateRequest request) {
        String scopeJson;
        if (request.scopes() == null) {
            scopeJson = ApiTokenScopes.DEFAULT_USER_SCOPE_JSON;
        } else {
            try {
                scopeJson = objectMapper.writeValueAsString(request.scopes());
            } catch (JsonProcessingException e) {
                throw new DomainBadRequestException("error.apiToken.scope.unknown", "invalid scope list");
            }
        }

        var result = principal.tokenCapabilities() == null
                ? apiTokenService.rotateToken(principal.userId(), request.name(), scopeJson, request.expiresAt())
                : apiTokenService.rotateToken(principal.userId(), request.name(), scopeJson, request.expiresAt(), principal);
        return ok("response.success.created", new TokenCreateResponse(
                result.rawToken(),
                result.entity().getId(),
                result.entity().getName(),
                result.entity().getTokenPrefix(),
                formatInstant(result.entity().getCreatedAt()),
                formatInstant(result.entity().getExpiresAt()),
                capabilities(result.entity()),
                legacyCompat(result.entity()),
                request.scopes() == null
        ));
    }

    /**
     * 列出令牌。
     */
    @GetMapping
    public ApiResponse<PageResponse<TokenSummaryResponse>> list(
            @AuthenticationPrincipal PlatformPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "") String query,
            @RequestParam(defaultValue = "ALL") TokenListStatus status) {
        var tokens = apiTokenService.listActiveTokens(principal.userId(), page, size, query, status);
        var result = tokens.map(t -> new TokenSummaryResponse(
            t.getId(),
            t.getName(),
            t.getTokenPrefix(),
            formatInstant(t.getCreatedAt()),
            formatInstant(t.getExpiresAt()),
            formatInstant(t.getLastUsedAt()),
            capabilities(t),
            legacyCompat(t)
        ));
        return ok("response.success.read", PageResponse.from(result));
    }

    /**
     * 撤销令牌。
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(
            @AuthenticationPrincipal PlatformPrincipal principal,
            @PathVariable Long id) {
        apiTokenService.revokeToken(id, principal.userId());
        return ResponseEntity.noContent().build();
    }

    /**
     * 更新令牌到期时间。
     */
    @PutMapping("/{id}/expiration")
    public ApiResponse<TokenSummaryResponse> updateExpiration(
            @AuthenticationPrincipal PlatformPrincipal principal,
            @PathVariable Long id,
            @RequestBody TokenExpirationUpdateRequest request) {
        var token = principal.tokenCapabilities() == null
                ? apiTokenService.updateExpiration(id, principal.userId(), request.expiresAt())
                : apiTokenService.updateExpiration(id, principal.userId(), request.expiresAt(), principal);
        return ok("response.success.updated", new TokenSummaryResponse(
                token.getId(),
                token.getName(),
                token.getTokenPrefix(),
                formatInstant(token.getCreatedAt()),
                formatInstant(token.getExpiresAt()),
                formatInstant(token.getLastUsedAt()),
                capabilities(token),
                legacyCompat(token)
        ));
    }

    /**
     * 获取令牌能力。
     */
    private List<String> capabilities(ApiToken token) {
        return scopeService.effectiveCapabilities(token.getScopeJson()).stream().sorted().toList();
    }

    /**
     * 判断令牌是否兼容旧版。
     */
    private boolean legacyCompat(ApiToken token) {
        return scopeService.parseScopes(token.getScopeJson()).contains(ApiTokenScopes.LEGACY_PUBLISH);
    }

    /**
     * 格式化时间。
     */
    private String formatInstant(Instant value) {
        return value == null ? "" : value.toString();
    }
}
