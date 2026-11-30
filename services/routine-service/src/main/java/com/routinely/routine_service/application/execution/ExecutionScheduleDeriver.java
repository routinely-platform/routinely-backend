package com.routinely.routine_service.application.execution;

import com.routinely.routine_service.application.execution.dto.ExecutionViewStatus;
import com.routinely.routine_service.domain.definition.RoutineDefinition;
import com.routinely.core.schedule.Weekdays;

import java.time.LocalDate;
import java.util.Optional;

/**
 * sparse 실행 상태 파생 엔진 — 저장되지 않은 미완료일의 표시 상태(PENDING/MISSED/UNRECORDED)를 루틴 스케줄
 * 유형으로 계산한다. (ADR-0038 sparse 저장, ADR-0039 반복 스케줄 모델)
 *
 * <p>두 개념을 구분한다.
 * <ul>
 *   <li><b>수행 가능(completable)</b> — 그 날 완료 처리를 허용하는가. 지정형(SPECIFIC_DAYS)은 지정 요일만,
 *       빈도형·DAILY은 아무 날. 완료 API 검증에도 쓴다.</li>
 *   <li><b>의무(obligation)</b> — 미완료 시 결석(MISSED)/예정(PENDING)으로 표시되는 스케줄 의무일인가.
 *       지정형·DAILY만 의무이고, 빈도형은 per-day 의무가 없다(달성 = 완료 수/N, 특정일 MISSED 없음).</li>
 * </ul>
 *
 * <p>빈도형의 지난 미완료일은 결석이 아니므로 MISSED가 아니라 {@code UNRECORDED}(기록 없음)로 표시한다(#221).
 * 행이 있어야 조회 응답이 그 날짜의 {@code backfillable}을 실어 보낼 수 있다.
 *
 * <p><b>{@link RoutineDefinition}만 받는다</b> — 템플릿도 루틴도 같은 정의를 갖기 때문이다(ADR-0040).
 * 전에는 템플릿 엔티티를 받아 파생할 때마다 조회해야 했고, 그래서 템플릿을 고치면 과거 판정이
 * 소급되는 문제가 있었다.
 */
public final class ExecutionScheduleDeriver {

    private ExecutionScheduleDeriver() {
    }

    /**
     * 해당 날짜에 완료 처리가 가능한가.
     */
    public static boolean isCompletable(RoutineDefinition definition, LocalDate date) {
        return switch (definition.getScheduleType()) {
            case DAILY, WEEKLY_COUNT, MONTHLY_COUNT -> true;
            case SPECIFIC_DAYS -> Weekdays.contains(definition.getDaysOfWeek(), date.getDayOfWeek());
        };
    }

    /**
     * 해당 날짜가 스케줄상 반드시 수행해야 하는 날인지 판단한다.
     * 매일형은 매일, 지정형은 지정 요일이 의무일이다. 빈도형에는 날짜별 의무가 없다.
     * 완료 기록이 없는 의무일은 과거에는 MISSED, 미래에는 PENDING으로 표시한다.
     */
    private static boolean isObligation(RoutineDefinition definition, LocalDate date) {
        return switch (definition.getScheduleType()) {
            case DAILY -> true;
            case SPECIFIC_DAYS -> Weekdays.contains(definition.getDaysOfWeek(), date.getDayOfWeek());
            case WEEKLY_COUNT, MONTHLY_COUNT -> false;
        };
    }

    /**
     * 완료 기록이 없는 날짜의 파생 상태를 계산한다. 표시 대상이 아니면(지정형 비수행 요일, 빈도형 미래일 등)
     * 빈 값을 반환한다.
     *
     * <ul>
     *   <li>오늘: 수행 가능하면 PENDING(수행하라고 표시), 아니면 표시 안 함</li>
     *   <li>과거: 의무일(지정형 · DAILY)이면 MISSED. 의무일이 아니면 {@link #deriveUnrecorded} — 빈도형은
     *       UNRECORDED(기록 없음, 결석 아님), 지정형 비수행 요일은 표시 안 함</li>
     *   <li>미래: 의무일이면 PENDING(예정), 아니면 표시 안 함(빈도형 미래일은 진행률로만 표시)</li>
     * </ul>
     */
    public static Optional<ExecutionViewStatus> deriveStatus(RoutineDefinition definition, LocalDate date,
                                                             LocalDate today) {
        if (date.isEqual(today)) {
            return isCompletable(definition, date) ? Optional.of(ExecutionViewStatus.PENDING) : Optional.empty();
        }
        if (date.isBefore(today)) {
            return isObligation(definition, date)
                    ? Optional.of(ExecutionViewStatus.MISSED)
                    : deriveUnrecorded(definition, date);
        }
        return isObligation(definition, date) ? Optional.of(ExecutionViewStatus.PENDING) : Optional.empty();
    }

    /**
     * 지난 날짜 중 <b>의무일이 아닌 날</b>의 표시 상태(#221). 여기로 오는 날은 두 종류다 — 빈도형의 모든 지난 날,
     * 지정형의 비수행 요일. DAILY는 매일이 의무라 오지 않는다.
     *
     * <p>유형 이름이 아니라 {@link #isCompletable}로 가른다 — "그 날 완료할 수 있었나"가 곧 "인증할 칸을 보여 줄
     * 이유가 있나"이고, 완료 API 검증과 같은 판정을 써야 조회와 완료가 어긋나지 않는다. 새 스케줄 유형이 생겨도
     * {@code isCompletable} · {@code isObligation}의 switch가 컴파일 단계에서 분기를 요구하므로 여기는 따로 고칠 곳이 없다.
     */
    private static Optional<ExecutionViewStatus> deriveUnrecorded(RoutineDefinition definition, LocalDate date) {
        return isCompletable(definition, date) ? Optional.of(ExecutionViewStatus.UNRECORDED) : Optional.empty();
    }
}
