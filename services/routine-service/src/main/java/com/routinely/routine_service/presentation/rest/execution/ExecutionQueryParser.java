package com.routinely.routine_service.presentation.rest.execution;

import com.routinely.core.exception.BusinessException;
import com.routinely.routine_service.domain.execution.ExecutionStatus;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

import static com.routinely.core.exception.ErrorCode.VALIDATION_FAILED;

/**
 * 실행 기록 조회({@code GET /api/v1/routine-executions})의 쿼리 파라미터를 해석한다(#225).
 *
 * <p>컨트롤러는 원문을 {@code @RequestParam String}으로 받아 여기에 넘기고, 검증이 끝난 값({@link Query})을 받는다.
 * 실패하면 첫 오류 하나를 {@code BusinessException(VALIDATION_FAILED)}로 던진다. 검사 순서:
 * <ol>
 *   <li>date와 startDate/endDate를 함께 보냈는가 — 값이 비어 있어도 "보냈다"로 본다
 *   <li>날짜 형식 — date 또는 startDate · endDate
 *   <li>기간이 완결되었는가 · 순서 · 366일 상한
 *   <li>routineId · status
 * </ol>
 */
final class ExecutionQueryParser {

    /** 날짜를 start/end 포함으로 전개하므로 최대 366개 날짜 = between 0~365. */
    static final long MAX_QUERY_RANGE_DAYS = 366;

    private ExecutionQueryParser() {
    }

    /** 검증이 끝난 조회 조건. 단일 날짜 조회는 startDate와 endDate가 같다. */
    record Query(LocalDate startDate, LocalDate endDate, @Nullable Long routineId, @Nullable ExecutionStatus status) {
    }

    static Query parse(@Nullable String date, @Nullable String startDate, @Nullable String endDate,
                       @Nullable String routineId, @Nullable String status) {
        if (date != null && (startDate != null || endDate != null)) {
            throw new BusinessException(VALIDATION_FAILED, "date는 startDate/endDate와 함께 사용할 수 없습니다.");
        }

        LocalDate start;
        LocalDate end;
        if (date != null) {
            // 빈 값 · 공백뿐인 date 단독 요청도 형식 오류다 — 예전에는 null이 범위 검사까지 가서 500이었다
            start = parseRequiredDate(date, "date");
            end = start;
        } else {
            start = parseDate(startDate, "startDate");
            end = parseDate(endDate, "endDate");
            if (start == null || end == null) {
                throw new BusinessException(VALIDATION_FAILED, "date 또는 startDate와 endDate가 모두 필요합니다.");
            }
        }
        validateRange(start, end);

        return new Query(start, end, parseRoutineId(routineId), parseStatus(status));
    }

    /**
     * 비어 있으면 형식 오류. 실행 완료 · 취소의 경로 변수 date와 달리 "필수입니다."가 아니라 형식 문구를 쓴다 —
     * 파라미터를 보냈지만 값이 날짜가 아니기 때문이다.
     */
    private static LocalDate parseRequiredDate(String value, String parameterName) {
        LocalDate parsed = parseDate(value, parameterName);
        if (parsed == null) {
            throw invalidDate(parameterName);
        }
        return parsed;
    }

    /** 비어 있으면 null. 앞뒤 공백은 지운다. 없는 날짜(2026-02-30)도 거부한다. */
    static @Nullable LocalDate parseDate(@Nullable String value, String parameterName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw invalidDate(parameterName);
        }
    }

    private static BusinessException invalidDate(String parameterName) {
        return new BusinessException(VALIDATION_FAILED, "%s는 YYYY-MM-DD 형식이어야 합니다.".formatted(parameterName));
    }

    private static void validateRange(LocalDate start, LocalDate end) {
        if (start.isAfter(end)) {
            throw new BusinessException(VALIDATION_FAILED, "startDate는 endDate보다 늦을 수 없습니다.");
        }
        if (ChronoUnit.DAYS.between(start, end) >= MAX_QUERY_RANGE_DAYS) {
            throw new BusinessException(VALIDATION_FAILED,
                    "조회 기간은 %d일을 초과할 수 없습니다.".formatted(MAX_QUERY_RANGE_DAYS));
        }
    }

    private static @Nullable Long parseRoutineId(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(VALIDATION_FAILED, "routineId는 숫자여야 합니다.");
        }
    }

    private static @Nullable ExecutionStatus parseStatus(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return ExecutionStatus.valueOf(value.trim());
        } catch (IllegalArgumentException e) {
            String allowed = Arrays.stream(ExecutionStatus.values())
                    .map(Enum::name)
                    .collect(Collectors.joining(", "));
            throw new BusinessException(VALIDATION_FAILED, "status는 %s 중 하나여야 합니다.".formatted(allowed));
        }
    }
}
