package com.routinely.web.openapi;

import com.routinely.core.exception.ErrorCode;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 이 API가 던지는 오류를 명세에 선언한다(#219). 응답 상태는 {@link ErrorCode#getStatus()}에서 나온다.
 *
 * <p>선언하는 것은 <b>서비스 코드에서 실제로 던지는 것</b>뿐이다(컨트롤러 · 서비스 · 도메인의 {@code BusinessException}).
 * 보호 API 401 · {@code @Valid} 본문 400 · 본문과 경로 변수의 400 {@code BAD_REQUEST}는 자동으로 붙으므로 선언하지 않는다
 * ({@code ErrorResponseCustomizer}). 정상 운영에서 나지 않는 500(데이터 이상 · 직렬화 실패)도 선언하지 않는다.
 *
 * <pre>{@code
 * @ApiErrorCode(value = ErrorCode.ROUTINE_NOT_FOUND)
 * @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "챌린지 루틴은 중단할 수 없다")
 * }</pre>
 *
 * <p>같은 코드를 여러 번 선언하면 예시 하나로 모이고 {@link #reason()}이 목록이 된다.
 * 예시의 {@code message}는 {@link ErrorCode}의 기본 문구다 — 실제 문구는 상황마다 다를 수 있고, 클라이언트는 {@code errorCode}로 분기한다.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(ApiErrorCodes.class)
public @interface ApiErrorCode {

    ErrorCode value();

    /** 이 코드가 이 API에서 나는 경우. 코드 이름이 스스로 설명하면 비워 둔다. */
    String reason() default "";
}
