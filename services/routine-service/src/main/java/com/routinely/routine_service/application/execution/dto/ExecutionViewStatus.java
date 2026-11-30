package com.routinely.routine_service.application.execution.dto;

import com.routinely.routine_service.domain.execution.ExecutionStatus;

/**
 * 실행 기록 <b>조회 응답</b>의 상태 — 저장 상태({@link ExecutionStatus})에 표시 전용 값 하나를 더한 집합이다(#221).
 *
 * <p>domain {@link ExecutionStatus}는 DB {@code ck_re_status} CHECK와 같은 집합이라는 계약이 있어, 저장되지 않는
 * 표시용 값을 거기에 넣지 않는다. 대신 조회 경로(파생 · 응답)만 이 타입을 쓴다. 완료 · 취소 응답은 domain 값을 그대로 쓴다.
 *
 * <ul>
 *   <li>{@code PENDING} · {@code COMPLETED} · {@code MISSED} — domain과 같은 뜻</li>
 *   <li>{@code UNRECORDED} — 빈도형(WEEKLY_COUNT · MONTHLY_COUNT)의 <b>지난 미완료일</b>. 기록이 없을 뿐 결석이 아니다.
 *       인증할 수 있는지는 행의 {@code backfillable}이 말한다. {@code ?status=} 필터로는 받지 않는다</li>
 * </ul>
 */
public enum ExecutionViewStatus {
    PENDING, COMPLETED, MISSED, UNRECORDED;

    /** 저장 · 필터 상태를 조회 상태로 옮긴다. 모든 domain 값은 같은 이름의 조회 값이 있다. */
    public static ExecutionViewStatus from(ExecutionStatus status) {
        return switch (status) {
            case PENDING -> PENDING;
            case COMPLETED -> COMPLETED;
            case MISSED -> MISSED;
        };
    }
}
