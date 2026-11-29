package com.routinely.user_service.presentation.rest;

import com.routinely.core.response.ApiResponse;
import com.routinely.user_service.application.user.NicknameCooldownException;
import com.routinely.web.handler.GlobalExceptionHandler;
import com.routinely.user_service.presentation.rest.user.dto.response.NicknameCooldownResponseData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("UserServiceExceptionHandler")
class UserServiceExceptionHandlerTest {

    @Test
    @DisplayName("닉네임쿨다운예외_구조화된data와함께409응답")
    void handleNicknameCooldown_returnsConflictWithPayload() {
        UserServiceExceptionHandler handler = new UserServiceExceptionHandler();
        LocalDateTime nicknameChangeableAt = LocalDateTime.of(2026, 5, 29, 9, 0);
        NicknameCooldownException exception = new NicknameCooldownException(20, nicknameChangeableAt);

        ResponseEntity<ApiResponse<NicknameCooldownResponseData>> response = handler.handleNicknameCooldown(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().isSuccess()).isFalse();
        assertThat(response.getBody().getErrorCode()).isEqualTo("NICKNAME_CHANGE_COOLDOWN_ACTIVE");
        assertThat(response.getBody().getMessage()).isEqualTo("닉네임은 아직 변경할 수 없습니다. 20일 후 다시 시도해주세요.");
        assertThat(response.getBody().getData()).isEqualTo(new NicknameCooldownResponseData(20, nicknameChangeableAt));
    }

    @Test
    @DisplayName("닉네임쿨다운예외_공통처리기와함께등록돼도_전용처리기가이기고_JSON을받지않는Accept여도_409와JSON본문")
    void handleNicknameCooldown_withGlobalHandlerAndImageAccept_specificHandlerWinsWithJsonBody() throws Exception {
        // 실제 서비스처럼 공통 처리기를 함께 등록한다. 전용 처리기(@Order HIGHEST_PRECEDENCE)가 밀리면 data가 빠진 409가 나온다
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new CooldownController())
                .setControllerAdvice(new GlobalExceptionHandler(), new UserServiceExceptionHandler())
                .build();

        mockMvc.perform(get("/cooldown").accept(MediaType.IMAGE_PNG))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.errorCode").value("NICKNAME_CHANGE_COOLDOWN_ACTIVE"))
                .andExpect(jsonPath("$.message").value("닉네임은 아직 변경할 수 없습니다. 20일 후 다시 시도해주세요."))
                .andExpect(jsonPath("$.data.remaining_days").value(20))
                .andExpect(jsonPath("$.data.nickname_changeable_at").exists());
    }

    @RestController
    static class CooldownController {

        @GetMapping("/cooldown")
        void cooldown() {
            throw new NicknameCooldownException(20, LocalDateTime.of(2026, 5, 29, 9, 0));
        }
    }
}
