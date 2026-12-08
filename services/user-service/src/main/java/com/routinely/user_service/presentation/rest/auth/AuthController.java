package com.routinely.user_service.presentation.rest.auth;

import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.response.ApiResponse;
import com.routinely.user_service.application.auth.AuthService;
import com.routinely.user_service.application.auth.dto.LoginResult;
import com.routinely.user_service.application.auth.dto.UserResult;
import com.routinely.user_service.infrastructure.config.JwtProperties;
import com.routinely.user_service.presentation.rest.auth.dto.request.LoginRequest;
import com.routinely.user_service.presentation.rest.auth.dto.request.SignUpRequest;
import com.routinely.user_service.presentation.rest.auth.dto.response.AuthSessionResponse;
import com.routinely.user_service.presentation.rest.auth.dto.response.UserResponse;
import com.routinely.web.openapi.ApiErrorCode;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;

// signup · login · refresh · logout은 게이트웨이 공개 경로(JwtAuthenticationFilter.PUBLIC_ENDPOINTS)다.
// 빈 @SecurityRequirements로 명세에서 전역 Bearer를 빼 security: []로 표시한다(#201).
@RestController
@RequestMapping("/api/v1/auth")
@SecurityRequirements
public class AuthController {

    private static final String REFRESH_TOKEN_COOKIE = "refresh_token";

    private final AuthService authService;
    private final JwtProperties jwtProperties;

    public AuthController(AuthService authService, JwtProperties jwtProperties) {
        this.authService = authService;
        this.jwtProperties = jwtProperties;
    }

    @PostMapping("/signup")
    @ApiErrorCode(value = ErrorCode.EMAIL_ALREADY_EXISTS, reason = "이미 가입된 이메일. 동시 가입 경합 포함")
    @ApiErrorCode(value = ErrorCode.NICKNAME_ALREADY_EXISTS, reason = "이미 쓰는 닉네임. 동시 가입 경합 포함")
    @ResponseStatus(HttpStatus.CREATED) // 명세에 201을 적는다(springdoc은 ResponseEntity.status를 읽지 못한다)
    public ResponseEntity<ApiResponse<UserResponse>> signUp(
            @RequestBody @Valid SignUpRequest request) {

        UserResult result = authService.signUp(request.toCommand());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("회원가입에 성공했습니다.", UserResponse.from(result)));
    }

    @PostMapping("/login")
    @ApiErrorCode(value = ErrorCode.INVALID_CREDENTIALS, reason = "없는 이메일 · 탈퇴한 사용자 · 비밀번호 불일치를 구분하지 않는다")
    public ResponseEntity<ApiResponse<AuthSessionResponse>> login(
            @RequestBody @Valid LoginRequest request) {

        LoginResult result = authService.login(request.toCommand());
        ResponseCookie cookie = buildRefreshCookie(result.refreshToken(), jwtProperties.refreshExpirationSeconds());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.ok("로그인에 성공했습니다.", AuthSessionResponse.from(result)));
    }

    @PostMapping("/refresh")
    // 공개 경로라 401이 자동으로 붙지 않는다 — 리프레시 토큰 오류는 선언한다
    @ApiErrorCode(value = ErrorCode.UNAUTHORIZED, reason = "refresh_token 쿠키가 없다")
    @ApiErrorCode(value = ErrorCode.UNAUTHORIZED, reason = "없는 토큰이거나 이미 쓴 토큰(재사용)")
    @ApiErrorCode(value = ErrorCode.UNAUTHORIZED, reason = "탈퇴한 사용자")
    public ResponseEntity<ApiResponse<AuthSessionResponse>> refresh(
            @CookieValue(name = REFRESH_TOKEN_COOKIE, required = false) String refreshToken) {

        if (refreshToken == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }

        LoginResult result = authService.refresh(refreshToken);
        ResponseCookie cookie = buildRefreshCookie(result.refreshToken(), jwtProperties.refreshExpirationSeconds());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.ok("토큰이 갱신되었습니다.", AuthSessionResponse.from(result)));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            @CookieValue(name = REFRESH_TOKEN_COOKIE, required = false) String refreshToken) {

        if (refreshToken != null) {
            authService.logout(refreshToken);
        }

        ResponseCookie expiredCookie = buildRefreshCookie("", 0);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, expiredCookie.toString())
                .body(ApiResponse.ok("로그아웃되었습니다.", null));
    }

    private ResponseCookie buildRefreshCookie(String value, long maxAge) {
        return ResponseCookie.from(REFRESH_TOKEN_COOKIE, value)
                .httpOnly(true)
                .secure(jwtProperties.refreshCookieSecure())
                .sameSite("Strict")
                .path("/api/v1/auth")
                .maxAge(maxAge)
                .build();
    }
}
