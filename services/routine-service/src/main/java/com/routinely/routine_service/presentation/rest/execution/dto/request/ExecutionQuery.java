package com.routinely.routine_service.presentation.rest.execution.dto.request;

import com.routinely.routine_service.domain.execution.ExecutionStatus;
import com.routinely.web.query.DateParam;
import com.routinely.web.query.EnumParam;
import com.routinely.web.query.LongParam;
import com.routinely.web.query.QueryValues;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /api/v1/routine-executions}의 쿼리 파라미터(#225).
 *
 * <p>날짜는 {@code date} 하나 또는 {@code startDate}+{@code endDate}로 받는다. 원문(String)을 그대로 들고 있고,
 * 단일 필드 오류는 {@code data.{파라미터명}}, 여러 값에 걸친 오류는 {@code data.{@AssertTrue 프로퍼티명}}으로 나간다.
 * 걸린 오류는 모두 낸다 — 형식이 틀린 날짜는 순서 · 기간 비교에서 빠져 같은 원인으로 두 번 나가지 않는다.
 *
 * <p>바인더는 {@link #FIELDS}만 읽는다({@code QueryBinders.restrict}).
 */
@Getter
@Setter
public class ExecutionQuery {

    public static final String[] FIELDS = {"date", "startDate", "endDate", "routineId", "status"};

    /** start/end 포함으로 날짜를 전개하므로 최대 366개 날짜 = between 0~365. */
    private static final long MAX_RANGE_DAYS = 366;

    /** 빈 값 · 공백뿐인 값도 "왔지만 형식이 틀림"이다(조합은 원문이 왔는지로 판단). */
    @DateParam(message = "date는 YYYY-MM-DD 형식이어야 합니다.", blankInvalid = true)
    private @Nullable String date;

    @DateParam(message = "startDate는 YYYY-MM-DD 형식이어야 합니다.")
    private @Nullable String startDate;

    @DateParam(message = "endDate는 YYYY-MM-DD 형식이어야 합니다.")
    private @Nullable String endDate;

    @LongParam(message = "routineId는 숫자여야 합니다.")
    private @Nullable String routineId;

    // 필터는 저장 상태 집합만 받는다 — 응답에만 나오는 UNRECORDED는 400(#221 결정 1-c · 1-d)
    @Parameter(description = "이 상태의 행만 돌려준다. UNRECORDED는 필터로 받지 않는다",
            schema = @Schema(implementation = ExecutionStatus.class))
    @EnumParam(type = ExecutionStatus.class, message = "status는 %s 중 하나여야 합니다.")
    private @Nullable String status;

    public void setDate(@Nullable String date) {
        this.date = QueryValues.normalize(date);
    }

    public void setStartDate(@Nullable String startDate) {
        this.startDate = QueryValues.normalize(startDate);
    }

    public void setEndDate(@Nullable String endDate) {
        this.endDate = QueryValues.normalize(endDate);
    }

    public void setRoutineId(@Nullable String routineId) {
        this.routineId = QueryValues.normalize(routineId);
    }

    public void setStatus(@Nullable String status) {
        this.status = QueryValues.normalize(status);
    }

    @AssertTrue(message = "date는 startDate/endDate와 함께 사용할 수 없습니다.")
    public boolean isDateWithoutRange() {
        return date == null || (startDate == null && endDate == null);
    }

    @AssertTrue(message = "date 또는 startDate와 endDate가 모두 필요합니다.")
    public boolean isRangeComplete() {
        return date != null || (!QueryValues.isAbsent(startDate) && !QueryValues.isAbsent(endDate));
    }

    @AssertTrue(message = "startDate는 endDate보다 늦을 수 없습니다.")
    public boolean isRangeOrdered() {
        LocalDate start = parsedStart();
        LocalDate end = parsedEnd();
        return start == null || end == null || !start.isAfter(end);
    }

    @AssertTrue(message = "조회 기간은 366일을 초과할 수 없습니다.")
    public boolean isRangeWithinLimit() {
        LocalDate start = parsedStart();
        LocalDate end = parsedEnd();
        return start == null || end == null || ChronoUnit.DAYS.between(start, end) < MAX_RANGE_DAYS;
    }

    /** 검증을 통과한 뒤에만 부른다. */
    public LocalDate fromDate() {
        return QueryValues.toDate(date != null ? date : startDate);
    }

    /** 검증을 통과한 뒤에만 부른다. */
    public LocalDate toDate() {
        return QueryValues.toDate(date != null ? date : endDate);
    }

    public @Nullable Long routineIdValue() {
        return QueryValues.toLong(routineId);
    }

    public @Nullable ExecutionStatus statusValue() {
        return QueryValues.toEnum(status, ExecutionStatus.class);
    }

    // 범위 모드에서 두 날짜가 모두 변환될 때만 값이 있다 — 형식 오류는 @DateParam이 따로 낸다
    private @Nullable LocalDate parsedStart() {
        return date != null ? null : QueryValues.toDateOrNull(startDate);
    }

    private @Nullable LocalDate parsedEnd() {
        return date != null ? null : QueryValues.toDateOrNull(endDate);
    }
}
