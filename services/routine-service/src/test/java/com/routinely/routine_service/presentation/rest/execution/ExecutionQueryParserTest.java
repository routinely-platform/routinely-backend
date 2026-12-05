package com.routinely.routine_service.presentation.rest.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.routine_service.domain.execution.ExecutionStatus;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@DisplayName("ExecutionQueryParser (#225)")
class ExecutionQueryParserTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);

    private static void assertRejected(Runnable call, String message) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .hasMessage(message)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("date만 주면 시작 · 종료일이 같다")
    void parse_singleDate() {
        ExecutionQueryParser.Query query = ExecutionQueryParser.parse("2026-11-30", null, null, null, null);

        assertThat(query).isEqualTo(new ExecutionQueryParser.Query(DAY, DAY, null, null));
    }

    @Test
    @DisplayName("범위와 필터를 변환한다")
    void parse_rangeAndFilters() {
        ExecutionQueryParser.Query query =
                ExecutionQueryParser.parse(null, "2026-11-01", " 2026-11-30 ", "7", "MISSED");

        assertThat(query).isEqualTo(
                new ExecutionQueryParser.Query(LocalDate.of(2026, 11, 1), DAY, 7L, ExecutionStatus.MISSED));
    }

    @Test
    @DisplayName("조회 기간 366일(between 365)은 받고 367일은 거부한다")
    void parse_rangeBoundary() {
        ExecutionQueryParser.Query query = ExecutionQueryParser.parse(null, "2026-01-01", "2027-01-01", null, null);
        assertThat(query.endDate()).isEqualTo(LocalDate.of(2027, 1, 1));

        assertRejected(() -> ExecutionQueryParser.parse(null, "2026-01-01", "2027-01-02", null, null),
                "조회 기간은 366일을 초과할 수 없습니다.");
    }

    @ParameterizedTest(name = "date={0} startDate={1} endDate={2} routineId={3} status={4} → {5}")
    @CsvSource(delimiter = '|', nullValues = "null", value = {
            // 빈 date 단독 — 예전에는 500(#225 결함)
            "''|null|null|null|null|date는 YYYY-MM-DD 형식이어야 합니다.",
            "' '|null|null|null|null|date는 YYYY-MM-DD 형식이어야 합니다.",
            // 빈 값도 보낸 것이다 — 조합 충돌이 먼저
            "''|2026-11-01|null|null|null|date는 startDate/endDate와 함께 사용할 수 없습니다.",
            "null|null|null|null|null|date 또는 startDate와 endDate가 모두 필요합니다.",
            "null|' '|2026-11-30|null|null|date 또는 startDate와 endDate가 모두 필요합니다.",
            // 형식이 범위 누락보다 먼저
            "null|2026-02-30|null|null|null|startDate는 YYYY-MM-DD 형식이어야 합니다.",
            // 범위가 필터보다 먼저
            "null|2026-12-01|2026-11-30|abc|DONE|startDate는 endDate보다 늦을 수 없습니다.",
            "2026-11-30|null|null|9223372036854775808|null|routineId는 숫자여야 합니다.",
            "2026-11-30|null|null|null|UNRECORDED|status는 PENDING, COMPLETED, MISSED 중 하나여야 합니다."})
    @DisplayName("첫 오류 하나를 기존 문구로 던진다")
    void parse_firstError(String date, String startDate, String endDate, String routineId, String status,
                          String message) {
        assertRejected(() -> ExecutionQueryParser.parse(date, startDate, endDate, routineId, status), message);
    }
}
