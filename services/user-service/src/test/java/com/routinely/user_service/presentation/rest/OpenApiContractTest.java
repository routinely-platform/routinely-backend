package com.routinely.user_service.presentation.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.routinely.web.openapi.OpenApiAutoConfiguration;
import com.routinely.web.openapi.OpenApiContract;
import java.net.http.HttpResponse;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * user-service의 OpenAPI 계약(#201) — 생성 · 유효성 · 기준 스냅샷 비교 · 신뢰 헤더 숨김.
 *
 * <p>명세는 기본으로 꺼져 있어(local만 켠다) 이 테스트에서만 켠다. 실제 포트로 띄워 GatewayAuthFilter까지 태운다.
 * 스냅샷: {@code docs/api/openapi/user-service.json}
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "springdoc.api-docs.enabled=true")
@ActiveProfiles("test")
@DisplayName("OpenAPI 계약")
class OpenApiContractTest {

    /** 게이트웨이 공개 경로(JwtAuthenticationFilter.PUBLIC_ENDPOINTS) */
    private static final Set<String> PUBLIC_ENDPOINTS = Set.of(
            "POST /api/v1/auth/signup", "POST /api/v1/auth/login",
            "POST /api/v1/auth/refresh", "POST /api/v1/auth/logout");

    @LocalServerPort
    private int port;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Value("${gateway.secret}")
    private String gatewaySecret;

    @Test
    @DisplayName("명세가 생성되고 유효하며 기준 스냅샷과 같다")
    void apiDocs_matchesSnapshot() {
        OpenApiContract.verifyAgainstSnapshot("user-service", apiDocs());
    }

    @Test
    @DisplayName("X-User-Id · X-Gateway-Secret은 명세 입력에서 빠진다")
    void apiDocs_hidesTrustedHeaders() {
        OpenApiContract.assertNoTrustedHeaderParameters(apiDocs());
    }

    @Test
    @DisplayName("명세 경로도 Gateway 시크릿이 없으면 401이다")
    void apiDocs_withoutGatewaySecret_unauthorized() {
        assertThat(OpenApiContract.get(port, "/v3/api-docs", null).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest(name = "POST {0}")
    @ValueSource(strings = {"/api/v1/auth/signup", "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout"})
    @DisplayName("게이트웨이 공개 경로 4개는 security: []로 표시된다")
    void apiDocs_publicAuthEndpoints_haveEmptySecurity(String path) {
        assertThat(OpenApiContract.effectiveSecurity(apiDocs(), "POST", path)).isEmpty();
    }

    @Test
    @DisplayName("공개 경로가 아닌 API는 전역 Bearer를 요구한다")
    void apiDocs_protectedEndpoint_requiresBearer() {
        assertThat(OpenApiContract.effectiveSecurity(apiDocs(), "GET", "/api/v1/users/me"))
                .containsExactly(OpenApiAutoConfiguration.BEARER_SCHEME);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"POST /api/v1/auth/signup"})
    @DisplayName("생성 API의 성공 응답은 명세에 201 하나로 적힌다")
    void apiDocs_createEndpoints_documented201(String endpoint) {
        String[] methodAndPath = endpoint.split(" ");
        assertThat(OpenApiContract.successResponseCodes(apiDocs(), methodAndPath[0], methodAndPath[1])).containsExactly("201");
    }

    @Test
    @DisplayName("이미지 업로드의 image 파트는 명세에서 필수다(동작은 EMPTY_FILE 400으로 거절)")
    void apiDocs_imageUpload_imageRequired() {
        assertThat(OpenApiContract.multipartRequiredFields(apiDocs(), "PUT", "/api/v1/users/me/profile-image")).containsExactly("image");
    }

    @Test
    @DisplayName("오류 응답의 errorCode는 ErrorCode에 있고, 응답 상태는 그 코드의 상태와 같다")
    void apiDocs_errorResponses_matchErrorCode() {
        OpenApiContract.assertErrorResponsesMatchErrorCode(apiDocs());
    }

    @Test
    @DisplayName("공통 오류(401 · 본문 400 · 경로 변수 400)와 선언한 오류가 핸들러마다 빠짐없이 붙는다")
    void apiDocs_errorResponses_matchHandlers() {
        OpenApiContract.assertErrorResponsesMatchHandlers(apiDocs(), handlerMapping, PUBLIC_ENDPOINTS);
    }

    private String apiDocs() {
        HttpResponse<String> response = OpenApiContract.get(port, "/v3/api-docs", gatewaySecret);
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }
}
