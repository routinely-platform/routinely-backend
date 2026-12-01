package com.routinely.web.handler;

import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.response.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.HandlerMapping;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 서블릿 서비스 공통 예외 처리기.
 *
 * <p>모든 오류 응답은 {@link ApiResponse#fail}이고 {@code Accept}와 상관없이 JSON이다(#217).
 * Content-Type을 직접 지정해 응답 협상을 건너뛴다 — {@code Accept: image/png} 같은 요청에도 본문이 빠지지 않는다.
 *
 * <p>처리 순서는 {@code @ExceptionHandler}의 타입 거리로 정해진다. 더 구체적인 전용 핸들러가 먼저고,
 * 나머지는 {@link #handleException}에 모인다. 거기서 {@link ErrorResponse}(Spring이 상태 코드를 붙여 둔 예외)면
 * 그 상태를 따르고, 아니면 500이다.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    // @Valid 검사 실패 시 Spring이 자동으로 던지는 예외 — BindingResult 파라미터 없이 동작
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Map<String, String>>> handleValidation(MethodArgumentNotValidException e) {
        Map<String, String> errors = new LinkedHashMap<>();
        for (FieldError fieldError : e.getBindingResult().getFieldErrors()) {
            errors.put(fieldError.getField(), fieldError.getDefaultMessage());
        }
        log.warn("Validation failed: {}", errors);
        return respond(HttpStatus.BAD_REQUEST, HttpHeaders.EMPTY, ApiResponse.fail(
                ErrorCode.VALIDATION_FAILED.getCode(),
                ErrorCode.VALIDATION_FAILED.getMessage(),
                errors
        ));
    }

    // multipart 최대 파일 크기 초과 — 컨트롤러 진입 전에 Spring 이 던지는 예외.
    // 프레임워크 상태는 413이지만 FILE_SIZE_EXCEEDED(400)로 낸다(기존 계약)
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUploadSize(MaxUploadSizeExceededException e) {
        log.warn("Upload size exceeded: {}", e.getMessage());
        return respond(ErrorCode.FILE_SIZE_EXCEEDED, HttpHeaders.EMPTY);
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusiness(BusinessException e) {
        ErrorCode errorCode = e.getErrorCode();
        HttpStatusCode status = HttpStatusCode.valueOf(errorCode.getStatus().getCode());
        // 5xx는 서버 쪽 실패라 원인 예외와 스택을 ERROR로 남긴다(저장소 · 외부 호출 실패 등).
        // 4xx는 클라이언트 요청 문제라 지금처럼 WARN 한 줄만 남긴다
        if (status.is5xxServerError()) {
            log.error("Server business exception: status={}, code={}, message={}",
                    status.value(), errorCode.getCode(), e.getMessage(), e);
        } else {
            log.warn("Business exception: code={}, message={}", errorCode.getCode(), e.getMessage());
        }
        return respond(status, HttpHeaders.EMPTY, ApiResponse.fail(errorCode.getCode(), e.getMessage()));
    }

    // 깨진 JSON 등 본문을 읽지 못함 — ErrorResponse가 아니라 상태 코드를 스스로 갖고 있지 않다
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotReadable(HttpMessageNotReadableException e,
                                                               HttpServletRequest request) {
        logClientError(request, HttpStatus.BAD_REQUEST, e);
        return respond(ErrorCode.BAD_REQUEST, HttpHeaders.EMPTY);
    }

    // 경로 변수 · 쿼리 · 헤더 값의 타입 변환 실패(/routines/abc) — ErrorResponse가 아니다.
    // 부모인 TypeMismatchException으로 넓히지 않는다. 형제인 ConversionNotSupportedException(변환기 없음)은
    // 서버 설정 문제라 500으로 남아야 한다
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e,
                                                                HttpServletRequest request) {
        logClientError(request, HttpStatus.BAD_REQUEST, e);
        return respond(ErrorCode.BAD_REQUEST, HttpHeaders.EMPTY);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleException(Exception e, HttpServletRequest request) {
        if (e instanceof ErrorResponse errorResponse) {
            return handleErrorResponse(e, errorResponse, request);
        }
        log.error("Unexpected error", e);
        return respond(ErrorCode.INTERNAL_SERVER_ERROR, HttpHeaders.EMPTY);
    }

    // Spring이 상태 코드를 붙여 둔 예외(404 · 405 · 415 · 400 누락 계열 · 503 등).
    // 상태와 헤더(405 Allow · 415 Accept)는 그대로 두고 본문만 공통 형식으로 바꾼다
    private ResponseEntity<ApiResponse<Void>> handleErrorResponse(Exception e, ErrorResponse errorResponse,
                                                                  HttpServletRequest request) {
        HttpStatusCode status = errorResponse.getStatusCode();
        HttpHeaders headers = errorResponse.getHeaders();
        if (status.is4xxClientError()) {
            logClientError(request, status, e);
            ErrorCode errorCode = clientErrorCode(status);
            return respond(status, headers, ApiResponse.fail(errorCode.getCode(), errorCode.getMessage()));
        }
        log.error("Server error: status={}, exception={}", status.value(), e.getClass().getSimpleName(), e);
        ErrorCode errorCode = status.value() == HttpStatus.SERVICE_UNAVAILABLE.value()
                ? ErrorCode.SERVICE_UNAVAILABLE
                : ErrorCode.INTERNAL_SERVER_ERROR;
        return respond(status, headers, ApiResponse.fail(errorCode.getCode(), errorCode.getMessage()));
    }

    // 표에 없는 4xx는 HTTP 상태를 그대로 두고 코드만 BAD_REQUEST로 둔다(폴백)
    private static ErrorCode clientErrorCode(HttpStatusCode status) {
        return switch (status.value()) {
            case 404 -> ErrorCode.NOT_FOUND;
            case 405 -> ErrorCode.METHOD_NOT_ALLOWED;
            case 406 -> ErrorCode.NOT_ACCEPTABLE;
            case 415 -> ErrorCode.UNSUPPORTED_MEDIA_TYPE;
            default -> ErrorCode.BAD_REQUEST;
        };
    }

    /*
     * 4xx는 스택 없이 WARN 한 줄. 요청에서 온 값은 남기지 않는다(#217).
     * e.getMessage()에는 본문 조각(깨진 JSON의 토큰) · 거부된 헤더 값이 실리고, 실제 경로에는 경로 변수 값이 남는다.
     * 그래서 컨트롤러가 매칭됐을 때의 경로 패턴(/api/v1/routines/{routineId})과 누락된 이름만 남긴다.
     * 매칭된 컨트롤러가 없으면(없는 경로 · 405) 경로를 남기지 않는다
     */
    private static void logClientError(HttpServletRequest request, HttpStatusCode status, Exception e) {
        log.warn("Client error: method={}, pattern={}, status={}, exception={}{}",
                request.getMethod(), matchedPattern(request), status.value(),
                e.getClass().getSimpleName(), missingName(e));
    }

    private static String matchedPattern(HttpServletRequest request) {
        Object handler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (handler instanceof HandlerMethod && pattern != null) {
            return pattern.toString();
        }
        return "-";
    }

    // 값이 아닌 이름만 — 코드에 선언된 이름이라 요청에서 온 값이 아니다
    private static String missingName(Exception e) {
        return switch (e) {
            case MissingRequestHeaderException ex -> ", missingHeader=" + ex.getHeaderName();
            case MissingServletRequestParameterException ex -> ", missingParameter=" + ex.getParameterName();
            case MissingServletRequestPartException ex -> ", missingPart=" + ex.getRequestPartName();
            case MethodArgumentTypeMismatchException ex -> ", parameter=" + ex.getName();
            default -> "";
        };
    }

    private static ResponseEntity<ApiResponse<Void>> respond(ErrorCode errorCode, HttpHeaders headers) {
        return respond(HttpStatusCode.valueOf(errorCode.getStatus().getCode()), headers,
                ApiResponse.fail(errorCode.getCode(), errorCode.getMessage()));
    }

    private static <T> ResponseEntity<ApiResponse<T>> respond(HttpStatusCode status, HttpHeaders headers,
                                                              ApiResponse<T> body) {
        return ResponseEntity.status(status)
                .headers(headers)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }
}
