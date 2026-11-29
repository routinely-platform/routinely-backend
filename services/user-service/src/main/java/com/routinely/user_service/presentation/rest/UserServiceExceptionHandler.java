package com.routinely.user_service.presentation.rest;

import com.routinely.core.response.ApiResponse;
import com.routinely.user_service.application.user.NicknameCooldownException;
import com.routinely.user_service.presentation.rest.user.dto.response.NicknameCooldownResponseData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public class UserServiceExceptionHandler {

    @ExceptionHandler(NicknameCooldownException.class)
    public ResponseEntity<ApiResponse<NicknameCooldownResponseData>> handleNicknameCooldown(NicknameCooldownException e) {
        log.warn(
                "Nickname cooldown active: remainingDays={}, changeableAt={}",
                e.getRemainingDays(),
                e.getNicknameChangeableAt()
        );
        NicknameCooldownResponseData data =
                new NicknameCooldownResponseData(e.getRemainingDays(), e.getNicknameChangeableAt());
        // 공통 처리기와 같이 Accept와 상관없이 JSON으로 낸다 — 협상에 맡기면 Accept: image/png에서 500 · 빈 본문이 된다(#217)
        return ResponseEntity.status(e.getErrorCode().getStatus().getCode())
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.fail(e.getErrorCode().getCode(), e.getMessage(), data));
    }
}
