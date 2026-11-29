package com.routinely.challenge_service.presentation.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.routinely.web.openapi.OpenApiContract;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

/**
 * 이 서비스에 common-web의 GlobalExceptionHandler가 등록되고 적용되는지 실제 HTTP로 본다(#217 · #208 방식).
 *
 * <p>빈이 있는지만 보면 처리기 우선순위나 등록 누락으로 없는 경로가 500이 되는 것을 놓친다. 그래서 응답을 본다.
 * {@code OpenApiDisabledTest}와 설정이 같아 컨텍스트를 새로 띄우지 않는다.
 * 시크릿이 없으면 GatewayAuthFilter가 먼저 401을 내므로 유효한 시크릿을 붙인다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DisplayName("없는 경로 응답 (공통 예외 처리기 등록)")
class UnknownPathResponseTest {

    @LocalServerPort
    private int port;

    @Value("${gateway.secret}")
    private String gatewaySecret;

    @Test
    @DisplayName("없는 경로는 404 NOT_FOUND 공통 형식으로 응답한다")
    void unknownPath_respondsWith404NotFound() {
        HttpResponse<String> response = OpenApiContract.get(port, "/api/v1/does-not-exist", gatewaySecret);

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body())
                .contains("\"success\":false")
                .contains("\"errorCode\":\"NOT_FOUND\"");
    }
}
