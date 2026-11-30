package com.routinely.routine_service.application.execution.dto;

import com.routinely.routine_service.domain.execution.ExecutionStatus;
import com.routinely.routine_service.domain.execution.RoutineExecution;

import com.routinely.routine_service.domain.feed.FeedCard;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 완료 처리 / 완료 취소 결과 — 처리 후 상태만 담는 최소 형태.
 *
 * <p>완료 취소는 행을 삭제하므로(sparse) executionId·completedAt·photoUrl은 없고, 상태는 <b>PENDING 고정</b>이다.
 * 그 날짜가 조회에서 실제로 어떻게 보이는지(MISSED · UNRECORDED · 행 없음 등)는 이 값이 말하지 않는다(#221 결정 1-e).
 */
public record ExecutionCompleteResult(
        Long executionId,
        Long routineId,
        LocalDate scheduledDate,
        ExecutionStatus status,
        LocalDateTime completedAt,
        String photoUrl, Long feedCardId) {

    public static ExecutionCompleteResult from(RoutineExecution execution, FeedCard card) {
        return new ExecutionCompleteResult(
                execution.getId(),
                execution.getRoutineId(),
                execution.getScheduledDate(),
                execution.getStatus(),
                execution.getCompletedAt(),
                card == null ? null : card.getPhotoUrl(),
                card == null ? null : card.getId()
        );
    }

    /**
     * 완료 취소 결과 — 행을 지웠다는 응답이다. {@code status}는 날짜와 무관하게 <b>PENDING 고정</b>이다.
     * 그 날의 실제 표시 상태(지난 의무일 MISSED · 빈도형 지난 날 UNRECORDED · 오늘 PENDING)는 조회로 확인한다
     * (#221 결정 1-e — 프론트는 취소 뒤 다시 조회한다).
     */
    public static ExecutionCompleteResult cancelled(Long routineId, LocalDate scheduledDate) {
        return new ExecutionCompleteResult(
                null, routineId, scheduledDate, ExecutionStatus.PENDING, null, null, null);
    }
}
