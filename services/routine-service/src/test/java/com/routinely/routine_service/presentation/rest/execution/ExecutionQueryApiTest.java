package com.routinely.routine_service.presentation.rest.execution;

import com.routinely.routine_service.application.execution.RoutineExecutionCompletionService;
import com.routinely.routine_service.application.execution.RoutineExecutionService;
import com.routinely.routine_service.application.execution.dto.ExecutionResult;
import com.routinely.routine_service.application.execution.dto.ExecutionViewStatus;
import com.routinely.routine_service.domain.execution.ExecutionStatus;
import com.routinely.web.handler.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 실행 기록 조회의 HTTP 계약(#221) — 상태가 JSON 문자열로 나가는지, 응답 전용 값을 필터로 보내면 공통 예외 처리기가
 * 400 VALIDATION_FAILED로 돌려주는지 본다. 컨트롤러 단위 테스트는 메서드를 직접 부르고 OpenAPI 테스트는 스키마만
 * 비교해, 직렬화 설정이나 예외 매핑이 바뀌어도 통과할 수 있기 때문이다.
 */
@WebMvcTest(controllers = RoutineExecutionController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("실행 기록 조회 HTTP 계약 (#221)")
class ExecutionQueryApiTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);

    @Autowired MockMvc mvc;
    @MockitoBean RoutineExecutionService executions;
    @MockitoBean RoutineExecutionCompletionService completions;

    @Test
    @DisplayName("네_상태는_모두_이름_문자열로_나가고_UNRECORDED행은_backfillable을_싣는다")
    void statuses_serializeAsNames() throws Exception {
        when(executions.getMyExecutions(eq(1L), isNull(), isNull(), eq(DAY.minusDays(3)), eq(DAY)))
                .thenReturn(List.of(
                        ExecutionResult.derived(7L, "주 3회 운동", DAY, ExecutionViewStatus.PENDING, true),
                        ExecutionResult.derived(7L, "주 3회 운동", DAY.minusDays(1), ExecutionViewStatus.UNRECORDED, true),
                        ExecutionResult.derived(8L, "스트레칭", DAY.minusDays(2), ExecutionViewStatus.MISSED, true),
                        ExecutionResult.derived(7L, "주 3회 운동", DAY.minusDays(3), ExecutionViewStatus.COMPLETED, false)));

        mvc.perform(get("/api/v1/routine-executions").header("X-User-Id", 1)
                        .param("startDate", DAY.minusDays(3).toString()).param("endDate", DAY.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("PENDING"))
                .andExpect(jsonPath("$.data[1].status").value("UNRECORDED"))
                .andExpect(jsonPath("$.data[1].backfillable").value(true))
                .andExpect(jsonPath("$.data[1].executionId").doesNotExist())
                .andExpect(jsonPath("$.data[2].status").value("MISSED"))
                .andExpect(jsonPath("$.data[3].status").value("COMPLETED"));
    }

    @Test
    @DisplayName("status_UNRECORDED_필터는_400_VALIDATION_FAILED이고_서비스를부르지않는다")
    void unrecordedFilter_returns400() throws Exception {
        mvc.perform(get("/api/v1/routine-executions").header("X-User-Id", 1)
                        .param("date", DAY.toString()).param("status", "UNRECORDED"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
        verifyNoInteractions(executions);
    }

    @Test
    @DisplayName("저장상태_필터는_domain_값으로_서비스에넘긴다")
    void storedStatusFilter_passesDomainValue() throws Exception {
        when(executions.getMyExecutions(any(), any(), any(), any(), any())).thenReturn(List.of());

        mvc.perform(get("/api/v1/routine-executions").header("X-User-Id", 1)
                        .param("date", DAY.toString()).param("status", "COMPLETED"))
                .andExpect(status().isOk());
        verify(executions).getMyExecutions(1L, null, ExecutionStatus.COMPLETED, DAY, DAY);
    }
}
