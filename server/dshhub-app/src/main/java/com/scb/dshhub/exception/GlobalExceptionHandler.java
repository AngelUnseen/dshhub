package com.scb.dshhub.exception;

import com.scb.dshhub.auth.exception.AuthFlowException;
import com.scb.dshhub.auth.policy.RouteSecurityPolicyRegistry;
import com.scb.dshhub.controller.DshSessionArchiveController;
import com.scb.dshhub.dto.ApiResponse;
import com.scb.dshhub.dto.ApiResponseFactory;
import com.scb.dshhub.domain.shared.exception.LocalizedDomainException;
import com.scb.dshhub.domain.shared.exception.LocalizedMessage;
import com.scb.dshhub.metrics.DSHHubMetrics;
import com.scb.dshhub.observability.RequestIdAccessor;
import com.scb.dshhub.security.SensitiveLogSanitizer;
import com.scb.dshhub.storage.StorageAccessException;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Translates application, domain, auth, and infrastructure exceptions into the platform's JSON API
 * error envelope.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private final ApiResponseFactory apiResponseFactory;
    private final SensitiveLogSanitizer sensitiveLogSanitizer;
    private final DSHHubMetrics metrics;
    private final RequestIdAccessor requestIdAccessor;

    public GlobalExceptionHandler(ApiResponseFactory apiResponseFactory,
                                  SensitiveLogSanitizer sensitiveLogSanitizer,
                                  DSHHubMetrics metrics,
                                  RequestIdAccessor requestIdAccessor) {
        this.apiResponseFactory = apiResponseFactory;
        this.sensitiveLogSanitizer = sensitiveLogSanitizer;
        this.metrics = metrics;
        this.requestIdAccessor = requestIdAccessor;
    }

    @ExceptionHandler(LocalizedException.class)
    public ResponseEntity<ApiResponse<Void>> handleLocalizedError(LocalizedException ex,
                                                                  HttpServletRequest request) {
        return renderLocalizedError(ex, ex.status(), request);
    }

    @ExceptionHandler(AuthFlowException.class)
    public ResponseEntity<ApiResponse<Void>> handleAuthFlowException(AuthFlowException ex,
                                                                     HttpServletRequest request) {
        return renderLocalizedError(ex, ex.getStatus(), request);
    }

    /**
     * 领域错误的<b>唯一渲染点</b>：技能侧与插件侧共用同一个 {@code ApiResponse} 信封
     * （design §7.3 / §7.4.1 收敛后的口径）。
     *
     * <p>插件错误不再有专属异常类，也不再返回裸 {@code PluginError} 响应体：稳定的
     * {@code errorCode} 与机器可读的 {@code details} 由 {@link LocalizedDomainException}
     * 携带，在这里落到信封的 {@code errorCode} / {@code details} 字段。技能侧异常不带码时，
     * 这两个字段按 {@code NON_NULL} 省略，信封其余字段集合与既有契约保持一致。
     *
     * <p>{@code msg} 只是本地化文案：解析不到时回落为消息码，
     * <b>绝不回显堆栈、内部路径、registry 地址或凭据</b>。
     */
    @ExceptionHandler(LocalizedDomainException.class)
    public ResponseEntity<ApiResponse<Void>> handleLocalizedDomainException(
            LocalizedDomainException ex,
            HttpServletRequest request) {
        HttpStatus status = HttpStatus.valueOf(ex.statusCode());
        logHandledException(status, ex.messageCode(), request);
        // 暂存包被篡改（§7.6.4）：409 + 不返回任何字节 + P1 告警（附 versionId / 期望与实际
        // sha512 前 16 位）。任何错误体都可能被当成"内容"缓存或误用，这里刻意空 body（S9）。
        if ("PLUGIN_CONFLICT_STAGED_PACKAGE_MISMATCH".equals(ex.errorCode())) {
            logger.warn("Staged package mismatch, refusing to return any bytes [requestId={}, "
                            + "method={}, path={}, authentication={}, versionId={}, "
                            + "expectedSha512Prefix={}, actualSha512Prefix={}, result=mismatch]",
                    requestIdAccessor.current(),
                    request.getMethod(),
                    sensitiveLogSanitizer.sanitizeRequestTarget(request),
                    resolveAuthenticationState(request),
                    ex.details().get("versionId"),
                    ex.details().get("expectedSha512Prefix"),
                    ex.details().get("actualSha512Prefix"));
            return ResponseEntity.status(status).build();
        }
        return ResponseEntity.status(status).body(apiResponseFactory.error(
                status.value(), ex.messageCode(), ex.errorCode(), ex.details(), ex.messageArgs()));
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiResponse<Void>> handlePersistenceConflict(
            RuntimeException ex,
            HttpServletRequest request) {
        logHandledException(HttpStatus.CONFLICT, "error.request.conflict", request);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(
                apiResponseFactory.error(409, "error.request.conflict"));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex,
                                                              HttpServletRequest request) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(FieldError::getDefaultMessage)
                .orElseGet(() -> ex.getBindingResult().getAllErrors().stream()
                        .findFirst()
                        .map(error -> error.getDefaultMessage())
                        .orElse(null));
        logHandledException(HttpStatus.BAD_REQUEST, "validation.request.invalid", request);
        if (msg == null || msg.isBlank()) {
            return ResponseEntity.badRequest().body(apiResponseFactory.error(400, "error.badRequest"));
        }
        return ResponseEntity.badRequest().body(apiResponseFactory.errorMessage(400, msg));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(IllegalArgumentException ex,
                                                              HttpServletRequest request) {
        logHandledException(HttpStatus.BAD_REQUEST, "error.badRequest", request);
        return ResponseEntity.badRequest().body(
                apiResponseFactory.error(400, "error.badRequest"));
    }

    @ExceptionHandler({
            MissingRequestHeaderException.class,
            MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class,
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleMvcBadRequest(Exception ex,
                                                                 HttpServletRequest request) {
        logHandledException(HttpStatus.BAD_REQUEST, "error.badRequest", request);
        return ResponseEntity.badRequest().body(
                apiResponseFactory.error(400, "error.badRequest"));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodValidation(
            HandlerMethodValidationException ex, HttpServletRequest request) {
        // Invalid controller results are server faults, not client input errors.
        return ex.isForReturnValue() ? handleGlobalException(ex, request) : handleMvcBadRequest(ex, request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotAllowed(
            HttpRequestMethodNotSupportedException ex,
            HttpServletRequest request) {
        logHandledException(HttpStatus.METHOD_NOT_ALLOWED, "error.methodNotAllowed", request);
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED);
        Set<HttpMethod> supportedMethods = ex.getSupportedHttpMethods();
        if (supportedMethods != null && !supportedMethods.isEmpty()) {
            response.allow(supportedMethods.toArray(HttpMethod[]::new));
        }
        return response.body(apiResponseFactory.error(405, "error.methodNotAllowed"));
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiResponse<Void>> handleNotFound(Exception ex,
                                                            HttpServletRequest request) {
        logHandledException(HttpStatus.NOT_FOUND, "error.notFound", request);
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(
                apiResponseFactory.error(404, "error.notFound"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleUploadTooLarge(
            MaxUploadSizeExceededException ex,
            HttpServletRequest request) {
        String code = isDshArchiveUpload(request) ? "error.dshArchive.tooLarge" : "error.request.tooLarge";
        logHandledException(HttpStatus.REQUEST_ENTITY_TOO_LARGE, code, request);
        return ResponseEntity.status(HttpStatus.REQUEST_ENTITY_TOO_LARGE).body(
                apiResponseFactory.error(413, code));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnsupportedMediaType(
            HttpMediaTypeNotSupportedException ex,
            HttpServletRequest request) {
        String code = isDshArchiveUpload(request)
                ? "error.dshArchive.unsupportedMediaType" : "error.unsupportedMediaType";
        logHandledException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, code, request);
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(
                apiResponseFactory.error(415, code));
    }

    private boolean isDshArchiveUpload(HttpServletRequest request) {
        return DshSessionArchiveController.UPLOAD_PATH.equals(RouteSecurityPolicyRegistry.requestPath(request));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotAcceptable(
            HttpMediaTypeNotAcceptableException ex,
            HttpServletRequest request) {
        logHandledException(HttpStatus.NOT_ACCEPTABLE, "error.notAcceptable", request);
        return ResponseEntity.status(HttpStatus.NOT_ACCEPTABLE).body(
                apiResponseFactory.error(406, "error.notAcceptable"));
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<ApiResponse<Void>> handleForbidden(SecurityException ex,
                                                             HttpServletRequest request) {
        logHandledException(HttpStatus.FORBIDDEN, "error.forbidden", request);
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(
                apiResponseFactory.error(403, "error.forbidden"));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException ex,
                                                                HttpServletRequest request) {
        logHandledException(HttpStatus.FORBIDDEN, "error.forbidden", request);
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(
                apiResponseFactory.error(403, "error.forbidden"));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiResponse<Void>> handleSessionInvalidated(
            IllegalStateException ex, HttpServletRequest request) {
        if (ex.getMessage() != null && ex.getMessage().contains("Session was invalidated")) {
            logHandledException(HttpStatus.UNAUTHORIZED, "error.session.expired", request);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(apiResponseFactory.error(401, "error.session.expired"));
        }
        throw ex;
    }

    @ExceptionHandler(StorageAccessException.class)
    public ResponseEntity<ApiResponse<Void>> handleStorageAccess(StorageAccessException ex,
                                                                 HttpServletRequest request) {
        metrics.incrementStorageAccessFailure(ex.getOperation());

        logger.warn(
                "Object storage unavailable [requestId={}, method={}, path={}, authentication={}, operation={}, type={}]",
                requestIdAccessor.current(),
                request.getMethod(),
                sensitiveLogSanitizer.sanitizeRequestTarget(request),
                resolveAuthenticationState(request),
                ex.getOperation(),
                ex.getClass().getSimpleName()
        );
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(
                apiResponseFactory.error(503, "error.storage.unavailable"));
    }

    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public ResponseEntity<?> handleAsyncRequestTimeout(AsyncRequestTimeoutException ex,
                                                       HttpServletRequest request) {
        logHandledException(HttpStatus.REQUEST_TIMEOUT, "error.request.timeout", request);
        return ResponseEntity.status(HttpStatus.REQUEST_TIMEOUT).body(
                apiResponseFactory.error(408, "error.request.timeout"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGlobalException(Exception ex,
                                                                   HttpServletRequest request) {

        logger.error(
                "Unhandled API exception [requestId={}, method={}, path={}, authentication={}, type={}]",
                requestIdAccessor.current(),
                request.getMethod(),
                sensitiveLogSanitizer.sanitizeRequestTarget(request),
                resolveAuthenticationState(request),
                ex.getClass().getSimpleName()
        );
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(
                apiResponseFactory.error(500, "error.internal"));
    }

    private void logHandledException(HttpStatus status, String messageCode,
                                     HttpServletRequest request) {

        logger.info(
                "API request failed [requestId={}, status={}, method={}, path={}, authentication={}, code={}]",
                requestIdAccessor.current(),
                status.value(),
                request.getMethod(),
                sensitiveLogSanitizer.sanitizeRequestTarget(request),
                resolveAuthenticationState(request),
                messageCode
        );
    }

    private ResponseEntity<ApiResponse<Void>> renderLocalizedError(LocalizedMessage error,
                                                                   HttpStatus status,
                                                                   HttpServletRequest request) {
        logHandledException(status, error.messageCode(), request);
        return ResponseEntity.status(status).body(
                apiResponseFactory.error(status.value(), error.messageCode(), error.messageArgs()));
    }

    private String resolveAuthenticationState(HttpServletRequest request) {
        if (request.getUserPrincipal() instanceof Authentication authentication
                && authentication.isAuthenticated()) {
            return "authenticated";
        }
        return "anonymous";
    }

}

