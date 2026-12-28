package com.routinely.challenge_service.presentation.rest.challenge;

import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.routinely.challenge_service.application.ChallengeCreationService;
import com.routinely.challenge_service.application.ChallengeImageService;
import com.routinely.challenge_service.application.ChallengeLeaveService;
import com.routinely.challenge_service.application.ChallengeProfileQueryService;
import com.routinely.challenge_service.application.ChallengeService;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.web.handler.GlobalExceptionHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** 탈퇴 API의 선택 본문 계약 (#159). 본문이 없거나 값이 null이면 자동 승계로 넘긴다. */
@WebMvcTest(controllers = ChallengeController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("챌린지 탈퇴 API (#159)")
class ChallengeLeaveApiTest {

    @Autowired MockMvc mvc;
    @MockitoBean ChallengeService challengeService;
    @MockitoBean ChallengeCreationService challengeCreationService;
    @MockitoBean ChallengeProfileQueryService challengeProfileQueryService;
    @MockitoBean ChallengeImageService challengeImageService;
    @MockitoBean ChallengeLeaveService challengeLeaveService;

    private static MockHttpServletRequestBuilder leave() {
        return post("/api/v1/challenges/10/members/me/leave").header("X-User-Id", 100);
    }

    @Test
    @DisplayName("본문이 없으면 200이고 지목 없이 넘긴다")
    void noBody_delegatesWithoutDesignation() throws Exception {
        mvc.perform(leave())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("챌린지에서 탈퇴되었습니다."));
        verify(challengeLeaveService).leave(10L, 100L, null);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"{}", "{\"newLeaderUserId\":null}"})
    @DisplayName("빈 객체 · 명시적 null은 본문 없음과 같다")
    void emptyOrNull_delegatesWithoutDesignation(String body) throws Exception {
        mvc.perform(leave().contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        verify(challengeLeaveService).leave(10L, 100L, null);
    }

    @Test
    @DisplayName("지목 값을 그대로 넘긴다")
    void designated_delegatesValue() throws Exception {
        mvc.perform(leave().contentType(MediaType.APPLICATION_JSON).content("{\"newLeaderUserId\":42}"))
                .andExpect(status().isOk());
        verify(challengeLeaveService).leave(10L, 100L, 42L);
    }

    @Test
    @DisplayName("지목 검증 실패는 400 VALIDATION_FAILED와 사유 문구로 나간다")
    void designationRejected_400() throws Exception {
        doThrow(new BusinessException(ErrorCode.VALIDATION_FAILED, "자기 자신을 다음 방장으로 지목할 수 없습니다."))
                .when(challengeLeaveService).leave(10L, 100L, 100L);

        mvc.perform(leave().contentType(MediaType.APPLICATION_JSON).content("{\"newLeaderUserId\":100}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("자기 자신을 다음 방장으로 지목할 수 없습니다."));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"newLeaderUserId\":42.9}",
            "{\"newLeaderUserId\":42.0}",
            "{\"newLeaderUserId\":\"42\"}",
            "{\"newLeaderUserId\":\"\"}",
            "{\"newLeaderUserId\":true}",
            "{\"newLeaderUserId\":[42]}",
            "{\"newLeaderUserId\":{}}",
            "{\"newLeaderUserId\":99999999999999999999}"
    })
    @DisplayName("지목 값이 JSON 정수 · null이 아니면 바꿔 받지 않고 400 BAD_REQUEST다 — 소수를 잘라 다른 사람을 지목하거나 빈 문자열이 미지정이 되지 않는다")
    void nonIntegerDesignation_400WithoutCalling(String body) throws Exception {
        mvc.perform(leave().contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BAD_REQUEST"));
        verifyNoInteractions(challengeLeaveService);
    }

    @Test
    @DisplayName("본문이 없을 때 서비스는 지목 인자로 null을 받는다")
    void noBody_passesNullDesignation() throws Exception {
        mvc.perform(leave()).andExpect(status().isOk());
        verify(challengeLeaveService).leave(org.mockito.ArgumentMatchers.eq(10L),
                org.mockito.ArgumentMatchers.eq(100L), isNull());
    }
}
