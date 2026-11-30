package com.routinely.routine_service.presentation.rest.execution.dto.response;

import com.routinely.routine_service.application.execution.dto.ExecutionResult;
import com.routinely.routine_service.application.execution.dto.ExecutionViewStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.time.LocalDateTime;

public record ExecutionResponse(
        Long executionId,
        Long routineId,
        String title,
        LocalDate scheduledDate,
        @Schema(description = "PENDING 예정 · COMPLETED 완료 · MISSED 지난 의무일의 미완료 · "
                + "UNRECORDED 빈도형의 지난 미완료일(기록 없음, 결석 아님). 인증 가능 여부는 backfillable을 본다")
        ExecutionViewStatus status,
        LocalDateTime completedAt,
        String photoUrl,
        String memo, Long feedCardId,
        boolean backfillable) {

    public static ExecutionResponse from(ExecutionResult result) {
        return new ExecutionResponse(
                result.executionId(),
                result.routineId(),
                result.title(),
                result.scheduledDate(),
                result.status(),
                result.completedAt(),
                result.photoUrl(),
                result.memo(),
                result.feedCardId(),
                result.backfillable()
        );
    }
}
