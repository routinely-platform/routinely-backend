package com.routinely.notification_service;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 이 서비스에 common-web의 GlobalExceptionHandler가 등록되고 적용되는지 본다(#217 · #208 방식).
 *
 * <p>{@code GatewayAuthFilterRegistrationTest}와 설정이 같은 MOCK 컨텍스트를 재사용한다 — 실제 포트를 띄우면
 * 컨텍스트가 하나 더 생긴다. MockMvc도 같은 DispatcherServlet을 거치므로 처리기 적용 여부는 여기서 드러난다.
 * 필터는 붙이지 않는다(시크릿 검사는 GatewayAuthFilter 테스트가 맡는다).
 */
@SpringBootTest
@ActiveProfiles({"test"})
@DisplayName("없는 경로 응답 (공통 예외 처리기 등록)")
class UnknownPathResponseTest {

    @Autowired
    private WebApplicationContext context;

    @Test
    @DisplayName("없는 경로는 404 NOT_FOUND 공통 형식으로 응답한다")
    void unknownPath_respondsWith404NotFound() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();

        mockMvc.perform(get("/api/v1/does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
    }
}
