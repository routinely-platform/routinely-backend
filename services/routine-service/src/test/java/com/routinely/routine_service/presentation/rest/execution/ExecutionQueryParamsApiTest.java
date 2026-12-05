package com.routinely.routine_service.presentation.rest.execution;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.routinely.routine_service.application.execution.RoutineExecutionCompletionService;
import com.routinely.routine_service.application.execution.RoutineExecutionService;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 실행 기록 조회의 쿼리 파라미터 HTTP 계약(#225). 실패하면 첫 오류 하나가 최상위 {@code message}로 나가고 서비스는 호출되지 않는다.
 */
@WebMvcTest(controllers = RoutineExecutionController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("실행 기록 조회 쿼리 파라미터 (#225)")
class ExecutionQueryParamsApiTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 7, 24);
    private static final String FORMAT = "date는 YYYY-MM-DD 형식이어야 합니다.";
    private static final String CONFLICT = "date는 startDate/endDate와 함께 사용할 수 없습니다.";
    private static final String INCOMPLETE = "date 또는 startDate와 endDate가 모두 필요합니다.";
    private static final String START_FORMAT = "startDate는 YYYY-MM-DD 형식이어야 합니다.";

    @Autowired MockMvc mvc;
    @MockitoBean RoutineExecutionService service;
    @MockitoBean RoutineExecutionCompletionService completions;

    private static MockHttpServletRequestBuilder query() {
        return get("/api/v1/routine-executions").header("X-User-Id", 1);
    }

    private void expectRejected(MockHttpServletRequestBuilder request, String message) throws Exception {
        mvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(message))
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(service);
    }

    // ── 결함 수정 ──

    @ParameterizedTest(name = "date=\"{0}\"")
    @ValueSource(strings = {"", " "})
    @DisplayName("빈 date · 공백뿐인 date 단독 요청은 500이 아니라 400 형식 오류다")
    void blankDateAlone_rejectedAsFormat(String value) throws Exception {
        expectRejected(query().param("date", value), FORMAT);
    }

    @Test
    @DisplayName("빈 date와 범위를 함께 주면 조합 충돌이 먼저다 — 빈 값도 파라미터를 보낸 것이다")
    void blankDateWithRange_rejectedAsConflict() throws Exception {
        expectRejected(query().param("date", "").param("startDate", "2026-11-01").param("endDate", "2026-11-30"), CONFLICT);
    }

    // ── 회귀: 첫 오류 · 값 규칙 ──

    @Test
    @DisplayName("없는 startDate만 보내면 범위 누락보다 형식 오류가 먼저다")
    void impossibleStartDateAlone_formatFirst() throws Exception {
        expectRejected(query().param("startDate", "2026-02-30"), START_FORMAT);
    }

    @Test
    @DisplayName("조회 기간 366일(between 365)은 받아 서비스에 넘기고 367일은 거부한다")
    void rangeBoundary() throws Exception {
        when(service.getMyExecutions(any(), any(), any(), any(), any())).thenReturn(List.of());
        mvc.perform(query().param("startDate", "2026-01-01").param("endDate", "2027-01-01"))
                .andExpect(status().isOk());
        verify(service).getMyExecutions(1L, null, null, LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1));

        clearInvocations(service);
        expectRejected(query().param("startDate", "2026-01-01").param("endDate", "2027-01-02"),
                "조회 기간은 366일을 초과할 수 없습니다.");
    }

    @Test
    @DisplayName("날짜 형식은 startDate를 endDate보다 먼저 본다")
    void startDateFormatFirst() throws Exception {
        expectRejected(query().param("startDate", "2026-02-30").param("endDate", "bad"), START_FORMAT);
    }

    @Test
    @DisplayName("없는 날짜는 형식 오류다")
    void impossibleDate_rejected() throws Exception {
        expectRejected(query().param("date", "2026-02-30"), FORMAT);
        expectRejected(query().param("startDate", "2026-02-30").param("endDate", "2026-03-01"), START_FORMAT);
    }

    @Test
    @DisplayName("범위 오류가 routineId · status 오류보다 먼저다")
    void rangeBeforeFilters() throws Exception {
        expectRejected(query().param("startDate", "2026-07-25").param("endDate", "2026-07-24")
                .param("routineId", "abc").param("status", "DONE"), "startDate는 endDate보다 늦을 수 없습니다.");
    }

    @Test
    @DisplayName("제어문자만 있는 값(%00)은 값 없음이 아니라 그 필드의 형식 오류다")
    void controlCharacterOnly_rejectedAsFormat() throws Exception {
        expectRejected(query().param("date", "2026-07-24").param("routineId", "\u0000"), "routineId는 숫자여야 합니다.");
        for (String value : new String[] {"\u0000", "\u0000\u3000"}) {
            expectRejected(query().param("startDate", value).param("endDate", "2026-07-24"), START_FORMAT);
        }
    }

    @Test
    @DisplayName("앞뒤 공백이 붙은 유효한 값은 받는다")
    void paddedValues_accepted() throws Exception {
        when(service.getMyExecutions(any(), any(), any(), any(), any())).thenReturn(List.of());
        mvc.perform(query().param("date", " 2026-11-30 ").param("routineId", " 7 ").param("status", " COMPLETED "))
                .andExpect(status().isOk());
        LocalDate day = LocalDate.of(2026, 11, 30);
        verify(service).getMyExecutions(1L, 7L, ExecutionStatus.COMPLETED, day, day);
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
    @DisplayName("공백뿐인 범위 날짜는 미입력이라 범위 누락이다")
    void blankRangeDate_rejectedAsIncomplete() throws Exception {
        expectRejected(query().param("startDate", " ").param("endDate", "2026-11-30"), INCOMPLETE);
    }

    @Test
    @DisplayName("routineId 오버플로는 숫자 오류다")
    void routineIdOverflow_rejected() throws Exception {
        expectRejected(query().param("date", "2026-07-24").param("routineId", "9223372036854775808"),
                "routineId는 숫자여야 합니다.");
    }

    @Test
    @DisplayName("헤더 · 접두사(!, _) 파라미터는 읽지 않는다")
    void headersAndPrefixes_ignored() throws Exception {
        expectRejected(query().header("startDate", "2026-07-01").header("endDate", "2026-07-24")
                .param("!date", "2026-07-24").param("_date", "x"), INCOMPLETE);
    }
}
