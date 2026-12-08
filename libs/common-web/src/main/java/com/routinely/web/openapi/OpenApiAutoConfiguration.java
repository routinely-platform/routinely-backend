package com.routinely.web.openapi;

import com.routinely.core.constant.HeaderConstants;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;

/**
 * 서비스 OpenAPI 명세의 공통 설정(#201). user · routine · challenge가 공유한다.
 *
 * <p><b>조건</b> — springdoc은 common-web에 {@code compileOnly}라서, springdoc이 없는 서비스(chat · notification)에서는
 * {@link ConditionalOnClass}로 이 설정 전체가 빠진다. springdoc 타입은 이 클래스 밖으로 새지 않는다.
 * 명세가 꺼진 프로파일({@code springdoc.api-docs.enabled=false}, prod 기본)에서도 등록하지 않는다.
 *
 * <ul>
 *   <li><b>servers</b> — {@code /}. UI가 게이트웨이 origin에서 서빙되므로 Try it out이 게이트웨이로 간다.
 *       경로에 이미 {@code /api/v1}이 있어 접두사를 붙이지 않는다</li>
 *   <li><b>security</b> — 전역 Bearer. 공개 API는 컨트롤러에 빈 {@code @SecurityRequirements}를 달아 {@code security: []}로 뺀다</li>
 *   <li><b>신뢰 헤더 숨김</b> — {@code X-User-Id} · {@code X-Gateway-Secret}은 게이트웨이가 넣는 값이라 입력란에서 뺀다.
 *       <b>숨기는 것은 보안 통제가 아니다.</b> 클라이언트가 보낸 값은 게이트웨이가 지우고 덮어쓴다(#154 · ADR-0019)</li>
 *   <li><b>오류 응답</b>(#219) — operation마다 붙이는 것은 {@link ErrorResponseCustomizer}, 모든 API 공통은
 *       {@link #DESCRIPTION}에 한 번. 명세의 5xx는 <b>서비스가 내는 응답</b>이다(게이트웨이 변환은 안내만)</li>
 * </ul>
 */
@AutoConfiguration
@ConditionalOnClass({OpenAPI.class, OperationCustomizer.class})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "springdoc.api-docs.enabled", havingValue = "true", matchIfMissing = true)
public class OpenApiAutoConfiguration {

    public static final String BEARER_SCHEME = "bearerAuth";

    /**
     * 명세 첫머리. operation마다 같은 오류(클라이언트 헤더 · 게이트웨이가 정하는 것)는 여기에만 적는다(#219 선택지 2).
     * 게이트웨이는 서비스의 500 · 503을 503 기본 문구로 바꾼다 — 서킷 필터 {@code statusCodes}(#219 선택지 0).
     */
    static final String DESCRIPTION = """
            게이트웨이 Swagger UI(/swagger-ui.html)에서 호출한다. 보호 API는 로그인 응답의 accessToken을 Authorize에 넣는다.

            ## 오류 응답
            - 모든 오류 본문은 `ApiErrorResponse` 형식이다. **분기는 `errorCode`로 한다.** `message`는 상황별 문구라 예시(`ErrorCode` 기본 문구)와 다를 수 있다.
            - API마다 그 API에서 나는 오류만 적는다 — 보호 API의 401, 본문 · 경로 변수 · 쿼리의 400, API별 도메인 오류.
            - 400 `VALIDATION_FAILED`는 두 모양이다. 본문 필드 검증 실패는 `data`에 필드 → 문구 맵, 쿼리 · 경로 값 · 업무 규칙 위반은 최상위 `message` 하나다.

            ### 모든 API 공통 — API마다 적지 않는다
            | 상태 | errorCode | 언제 |
            |---|---|---|
            | 429 | `TOO_MANY_REQUESTS` | 게이트웨이 Rate Limit 초과. `Retry-After` 헤더 |
            | 503 | `SERVICE_UNAVAILABLE` | 게이트웨이 서킷 OPEN · 타임아웃 · Rate Limit 저장소 장애 |
            | 500 | `INTERNAL_SERVER_ERROR` | 예상하지 못한 서버 오류 |
            | 404 · 405 | `NOT_FOUND` · `METHOD_NOT_ALLOWED` | 없는 경로 · 메서드 |
            | 406 | `NOT_ACCEPTABLE` | `Accept`로 JSON을 받을 수 없다 |
            | 415 | `UNSUPPORTED_MEDIA_TYPE` | 본문 · 파일 API에 다른 `Content-Type` |

            **게이트웨이를 거치면 5xx가 바뀐다.** 이 명세의 5xx는 서비스가 내는 응답이다. 게이트웨이는 서비스의 500 · 503을 `503 SERVICE_UNAVAILABLE`(기본 문구)로 바꿔 돌려준다. 4xx는 그대로다.

            상태 코드 정책: 백엔드 저장소 `docs/requirements/api-spec.md` "HTTP 상태코드".
            """;

    private static final List<String> TRUSTED_HEADERS = List.of(
            HeaderConstants.USER_ID,
            HeaderConstants.GATEWAY_SECRET);

    @Bean
    public OpenAPI routinelyOpenApi(@Value("${spring.application.name:application}") String applicationName) {
        return new OpenAPI()
                .info(new Info()
                        .title(applicationName + " API")
                        .version("v1")
                        .description(DESCRIPTION))
                .servers(List.of(new Server().url("/").description("게이트웨이 origin")))
                .components(new Components().addSecuritySchemes(BEARER_SCHEME, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER_SCHEME));
    }

    @Bean
    public OperationCustomizer hideTrustedHeaders() {
        return (operation, handlerMethod) -> {
            List<Parameter> parameters = operation.getParameters();
            if (parameters != null) {
                parameters.removeIf(OpenApiAutoConfiguration::isTrustedHeader);
                if (parameters.isEmpty()) {
                    operation.setParameters(null);
                }
            }
            return operation;
        };
    }

    /** operation마다 오류 응답(자동 + {@link ApiErrorCode} 선언)을 붙인다(#219) */
    @Bean
    public OperationCustomizer errorResponses() {
        return new ErrorResponseCustomizer();
    }

    /**
     * 오류 응답이 가리키는 {@value ErrorResponseCustomizer#SCHEMA_NAME} 스키마를 등록한다.
     * 문서 전체 Customizer는 springdoc이 참조되지 않은 스키마를 정리한 뒤에 돌아, 여기서 넣은 스키마는 지워지지 않는다.
     */
    @Bean
    public OpenApiCustomizer errorResponseSchema() {
        return openApi -> {
            if (openApi.getComponents() == null) {
                openApi.setComponents(new Components());
            }
            openApi.getComponents().addSchemas(ErrorResponseCustomizer.SCHEMA_NAME, errorResponseSchemaDefinition());
        };
    }

    // swagger 모델의 빌더 메서드가 raw Schema를 돌려준다
    @SuppressWarnings({"rawtypes", "unchecked"})
    static Schema<?> errorResponseSchemaDefinition() {
        return new Schema<>()
                .type("object").types(Set.of("object"))
                .description("오류 응답 본문(ApiResponse.fail). 모든 오류가 같은 형식이다")
                .addProperty("success", new Schema<>().type("boolean").types(Set.of("boolean"))
                        .description("항상 false"))
                .addProperty("errorCode", new Schema<>().type("string").types(Set.of("string"))
                        .description("분기 기준. ErrorCode 이름"))
                .addProperty("message", new Schema<>().type("string").types(Set.of("string"))
                        .description("표시용 문구. 같은 errorCode라도 상황마다 다를 수 있다"))
                .addProperty("data", new Schema<>()
                        .description("선택. 본문 필드 검증 실패(VALIDATION_FAILED)는 필드 → 문구 맵, "
                                + "NICKNAME_CHANGE_COOLDOWN_ACTIVE는 쿨다운 정보. 그 밖의 오류에는 없다"))
                .required(List.of("success", "errorCode", "message"));
    }

    static boolean isTrustedHeader(Parameter parameter) {
        return "header".equals(parameter.getIn())
                && parameter.getName() != null
                && TRUSTED_HEADERS.stream().anyMatch(parameter.getName()::equalsIgnoreCase);
    }
}
