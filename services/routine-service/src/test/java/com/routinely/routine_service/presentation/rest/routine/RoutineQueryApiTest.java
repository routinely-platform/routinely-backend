package com.routinely.routine_service.presentation.rest.routine;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.routinely.routine_service.application.routine.RoutineService;
import com.routinely.routine_service.application.routine.dto.RoutineResult;
import com.routinely.web.handler.GlobalExceptionHandler;
import java.time.LocalDate;
import java.time.LocalTime;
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

/** 내 루틴 목록의 쿼리 파라미터 검사(#225). */
@WebMvcTest(controllers = RoutineController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("내 루틴 목록 쿼리 파라미터 (#225)")
class RoutineQueryApiTest {

    private static final RoutineResult RESULT = new RoutineResult(
            100L, 10L, "아침 러닝 30분", null,
            LocalDate.of(2026, 2, 1), LocalDate.of(2026, 3, 2), LocalTime.of(7, 0), null, true, "EXERCISE", "DAILY", null, null);

    @Autowired MockMvc mvc;
    @MockitoBean RoutineService routineService;

    private static MockHttpServletRequestBuilder query() {
        return get("/api/v1/routines").header("X-User-Id", 1);
    }

    @Test
    @DisplayName("필터를 변환해 서비스에 넘긴다")
    void filters_delegated() throws Exception {
        when(routineService.getMyRoutines(1L, Boolean.TRUE, 42L)).thenReturn(List.of(RESULT));

        mvc.perform(query().param("isActive", "true").param("challengeId", "42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("루틴 목록이 조회되었습니다."))
                .andExpect(jsonPath("$.data.length()").value(1));
        verify(routineService).getMyRoutines(1L, Boolean.TRUE, 42L);
    }

    @Test
    @DisplayName("필터가 없거나 공백뿐이면 null로 넘긴다")
    void noFilter_passesNull() throws Exception {
        mvc.perform(query()).andExpect(status().isOk());
        mvc.perform(query().param("isActive", " ").param("challengeId", "")).andExpect(status().isOk());
        verify(routineService, org.mockito.Mockito.times(2)).getMyRoutines(1L, null, null);
    }

    @Test
    @DisplayName("isActive는 대소문자를 무시하고 앞뒤 공백을 지운다")
    void isActive_caseInsensitive() throws Exception {
        mvc.perform(query().param("isActive", " TRUE ")).andExpect(status().isOk());
        verify(routineService).getMyRoutines(1L, Boolean.TRUE, null);
    }

    @ParameterizedTest(name = "isActive={0}")
    @ValueSource(strings = {"yes", "1", "on"})
    @DisplayName("isActive가 true · false가 아니면 거부한다")
    void invalidIsActive_rejected(String value) throws Exception {
        mvc.perform(query().param("isActive", value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("유효성 검사에 실패했습니다."))
                .andExpect(jsonPath("$.data.isActive").value("isActive는 true 또는 false여야 합니다."));
        verifyNoInteractions(routineService);
    }

    @ParameterizedTest(name = "challengeId={0}")
    @ValueSource(strings = {"abc", "9223372036854775808", "\u0000", "\u0000\u3000"})
    @DisplayName("challengeId가 long이 아니면 거부한다")
    void invalidChallengeId_rejected(String value) throws Exception {
        mvc.perform(query().param("challengeId", value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("유효성 검사에 실패했습니다."))
                .andExpect(jsonPath("$.data.challengeId").value("challengeId는 숫자여야 합니다."));
        verifyNoInteractions(routineService);
    }

    @Test
    @DisplayName("헤더 · 접두사 파라미터는 읽지 않는다")
    void headersAndPrefixes_ignored() throws Exception {
        mvc.perform(query().header("isActive", "true").param("!challengeId", "42").param("_isActive", "x"))
                .andExpect(status().isOk());
        verify(routineService).getMyRoutines(1L, null, null);
    }
}
