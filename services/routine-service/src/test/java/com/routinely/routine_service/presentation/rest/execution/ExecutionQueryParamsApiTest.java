package com.routinely.routine_service.presentation.rest.execution;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.routinely.routine_service.application.execution.RoutineExecutionCompletionService;
import com.routinely.routine_service.application.execution.RoutineExecutionService;
import com.routinely.routine_service.application.execution.dto.ExecutionResult;
import com.routinely.routine_service.application.execution.dto.ExecutionViewStatus;
import com.routinely.routine_service.domain.execution.ExecutionStatus;
import com.routinely.web.handler.GlobalExceptionHandler;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 실행 기록 조회의 쿼리 파라미터 검사(#225). 단일 필드 오류는 {@code data.{파라미터명}}, 조합 오류는 {@code data.{조합 키}}다.
 */
@WebMvcTest(controllers = RoutineExecutionController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("실행 기록 조회 쿼리 파라미터 (#225)")
class ExecutionQueryParamsApiTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 7, 24);
    private static final String FORMAT = "date는 YYYY-MM-DD 형식이어야 합니다.";

    @Autowired MockMvc mvc;
    @MockitoBean RoutineExecutionService service;
    @MockitoBean RoutineExecutionCompletionService completions;

    private static MockHttpServletRequestBuilder query() {
        return get("/api/v1/routine-executions").header("X-User-Id", 1);
    }

    private ResultActions expectRejected(MockHttpServletRequestBuilder request, String key, String message) throws Exception {
        ResultActions result = mvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("유효성 검사에 실패했습니다."))
                .andExpect(jsonPath("$.data." + key).value(message));
        verifyNoInteractions(service);
        return result;
    }

    // ── 기존 단위 테스트에서 옮긴 것 ──

    @Test
    @DisplayName("date와 startDate를 함께 주면 조합 오류다")
    void dateAndRange_rejected() throws Exception {
        expectRejected(query().param("date", "2026-07-24").param("startDate", "2026-07-01"),
                "dateWithoutRange", "date는 startDate/endDate와 함께 사용할 수 없습니다.");
    }

    @Test
    @DisplayName("date도 범위도 없으면 조합 오류다")
    void neither_rejected() throws Exception {
        expectRejected(query(), "rangeComplete", "date 또는 startDate와 endDate가 모두 필요합니다.");
    }

    @Test
    @DisplayName("date만 주면 start · end를 같게 해서 서비스에 넘긴다")
    void singleDate_delegates() throws Exception {
        when(service.getMyExecutions(eq(1L), isNull(), isNull(), eq(TODAY), eq(TODAY)))
                .thenReturn(List.of(ExecutionResult.derived(100L, "러닝", TODAY, ExecutionViewStatus.PENDING, true)));

        mvc.perform(query().param("date", "2026-07-24"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
        verify(service).getMyExecutions(1L, null, null, TODAY, TODAY);
    }

    @ParameterizedTest(name = "status={0}")
    @ValueSource(strings = {"UNRECORDED", "DONE", "completed"})
    @DisplayName("저장 상태가 아닌 status는 허용값 목록과 함께 거부한다 (#221)")
    void invalidStatus_rejected(String value) throws Exception {
        expectRejected(query().param("date", "2026-07-24").param("status", value),
                "status", "status는 PENDING, COMPLETED, MISSED 중 하나여야 합니다.");
    }

    @Test
    @DisplayName("조회 기간 366일(between 365)은 허용하고 367일은 거부한다")
    void rangeBoundary() throws Exception {
        when(service.getMyExecutions(any(), any(), any(), any(), any())).thenReturn(List.of());
        mvc.perform(query().param("startDate", "2026-01-01").param("endDate", "2027-01-01"))
                .andExpect(status().isOk());
        verify(service).getMyExecutions(1L, null, null, LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1));

        mvc.perform(query().param("startDate", "2026-01-01").param("endDate", "2027-01-02"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.data.rangeWithinLimit").value("조회 기간은 366일을 초과할 수 없습니다."));
        verifyNoMoreInteractions(service);
    }

    @Test
    @DisplayName("startDate가 endDate보다 늦으면 조합 오류다")
    void startAfterEnd_rejected() throws Exception {
        expectRejected(query().param("startDate", "2026-07-25").param("endDate", "2026-07-24"),
                "rangeOrdered", "startDate는 endDate보다 늦을 수 없습니다.");
    }

    // ── 회귀 ──

    @ParameterizedTest(name = "date=\"{0}\"")
    @ValueSource(strings = {"", " "})
    @DisplayName("빈 date · 공백뿐인 date 단독 요청은 500이 아니라 data.date 400이다")
    void blankDateAlone_rejectedAsFormat(String value) throws Exception {
        expectRejected(query().param("date", value), "date", FORMAT)
                .andExpect(jsonPath("$.data.rangeComplete").doesNotExist());
    }

    @Test
    @DisplayName("빈 date와 유효한 범위를 함께 주면 조합 오류다 — 빈 값도 파라미터가 온 것이다")
    void blankDateWithRange_rejectedAsCombination() throws Exception {
        expectRejected(query().param("date", "").param("startDate", "2026-11-01").param("endDate", "2026-11-30"),
                "dateWithoutRange", "date는 startDate/endDate와 함께 사용할 수 없습니다.")
                .andExpect(jsonPath("$.data.date").value(FORMAT));
    }

    @Test
    @DisplayName("없는 startDate만 보내면 형식 오류와 범위 누락을 함께 낸다(결정 6)")
    void impossibleStartDateAlone_reportsBoth() throws Exception {
        expectRejected(query().param("startDate", "2026-02-30"),
                "startDate", "startDate는 YYYY-MM-DD 형식이어야 합니다.")
                .andExpect(jsonPath("$.data.rangeComplete").value("date 또는 startDate와 endDate가 모두 필요합니다."))
                .andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test
    @DisplayName("제어문자만 있는 값(%00)은 값 없음이 아니라 그 필드의 형식 오류다")
    void controlCharacterOnly_rejectedAsFormat() throws Exception {
        expectRejected(query().param("date", "2026-07-24").param("routineId", "\u0000"),
                "routineId", "routineId는 숫자여야 합니다.");
        for (String value : new String[] {"\u0000", "\u0000\u3000"}) {
            expectRejected(query().param("startDate", value).param("endDate", "2026-07-24"),
                    "startDate", "startDate는 YYYY-MM-DD 형식이어야 합니다.")
                    .andExpect(jsonPath("$.data.rangeComplete").doesNotExist());
        }
    }

    @Test
    @DisplayName("앞뒤 공백이 붙은 유효한 날짜는 받는다")
    void paddedDate_accepted() throws Exception {
        when(service.getMyExecutions(any(), any(), any(), any(), any())).thenReturn(List.of());
        mvc.perform(query().param("date", " 2026-11-30 ").param("status", " COMPLETED "))
                .andExpect(status().isOk());
        LocalDate day = LocalDate.of(2026, 11, 30);
        verify(service).getMyExecutions(1L, null, ExecutionStatus.COMPLETED, day, day);
    }

    @Test
    @DisplayName("공백뿐인 선택 필터(routineId · status)는 값 없음으로 본다")
    void blankFilters_ignored() throws Exception {
        when(service.getMyExecutions(any(), any(), any(), any(), any())).thenReturn(List.of());
        mvc.perform(query().param("date", "2026-07-24").param("routineId", " ").param("status", " "))
                .andExpect(status().isOk());
        verify(service).getMyExecutions(1L, null, null, TODAY, TODAY);
    }

    @Test
    @DisplayName("공백뿐인 범위 날짜는 미입력이라 조합 오류다")
    void blankRangeDate_rejectedAsIncomplete() throws Exception {
        expectRejected(query().param("startDate", " ").param("endDate", "2026-11-30"),
                "rangeComplete", "date 또는 startDate와 endDate가 모두 필요합니다.")
                .andExpect(jsonPath("$.data.startDate").doesNotExist());
    }

    @Test
    @DisplayName("없는 날짜는 그 필드 형식 오류만 내고 순서 · 기간 비교에서 빠진다")
    void impossibleDate_rejected() throws Exception {
        expectRejected(query().param("date", "2026-02-30"), "date", FORMAT);
        expectRejected(query().param("startDate", "2026-02-30").param("endDate", "2026-03-01"),
                "startDate", "startDate는 YYYY-MM-DD 형식이어야 합니다.")
                .andExpect(jsonPath("$.data.rangeOrdered").doesNotExist())
                .andExpect(jsonPath("$.data.rangeComplete").doesNotExist());
    }

    @Test
    @DisplayName("routineId 오버플로는 숫자 오류다")
    void routineIdOverflow_rejected() throws Exception {
        expectRejected(query().param("date", "2026-07-24").param("routineId", "9223372036854775808"),
                "routineId", "routineId는 숫자여야 합니다.");
    }

    @Test
    @DisplayName("헤더 · 접두사(!, _) 파라미터는 읽지 않는다")
    void headersAndPrefixes_ignored() throws Exception {
        expectRejected(query().header("startDate", "2026-07-01").header("endDate", "2026-07-24")
                        .param("!date", "2026-07-24").param("_date", "x"),
                "rangeComplete", "date 또는 startDate와 endDate가 모두 필요합니다.");
    }
}
