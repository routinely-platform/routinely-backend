package com.routinely.web.openapi;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.routinely.core.exception.ErrorCode;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import jakarta.servlet.http.Part;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.core.MethodParameter;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.MultipartFile;

/**
 * operation마다 오류 응답을 붙인다(#219). 오류의 단일 출처는 {@link ErrorCode}다.
 *
 * <p><b>자동</b> — operation의 모양으로 판정되는 것만 붙인다. 붙은 것은 그 operation에서 실제로 난다.
 * <ul>
 *   <li>보호 API(실효 security가 비어 있지 않음) → 401 {@code UNAUTHORIZED}(게이트웨이)</li>
 *   <li>{@code @RequestBody @Valid} → 400 {@code VALIDATION_FAILED}, {@code data}에 필드 → 문구 맵</li>
 *   <li>JSON 본문 · 타입 변환이 필요한 경로 변수 · 쿼리(컬렉션은 원소 타입) · 필수 쿼리 → 400 {@code BAD_REQUEST}
 *       (깨진 JSON · 타입 오류 · 누락). 이름 없는 {@code Map}(쿼리 · 경로 변수 전체)은 제외</li>
 * </ul>
 * 클라이언트 헤더나 게이트웨이가 정하는 것(429 · 503 · 500 · 404 · 405 · 406 · 415)은 operation마다 같아서
 * 명세 첫머리({@code info.description})에 한 번만 적는다.
 *
 * <p><b>선언</b> — {@link ApiErrorCode}. 상태별로 묶고, 같은 상태에 코드가 여럿이면 예시가 여럿이다.
 * 같은 코드를 여러 번 선언하면 예시 하나에 이유가 모인다.
 *
 * <p><b>예시 본문</b> — {@code message}는 {@link ErrorCode}의 기본 문구다. 본문 필드 검증 예시의 {@code data}는
 * 자리표시({@code {"{field}": "{검증 문구}"}})이고, {@code data}를 싣는 코드는 {@link #EXAMPLE_DATA}에 있다.
 *
 * <p>스키마는 {@code $ref}로 {@value #SCHEMA_NAME}을 가리킨다. 스키마 등록은 문서 전체 Customizer가 한다
 * ({@link OpenApiAutoConfiguration}) — springdoc이 참조되지 않은 스키마를 정리한 <b>뒤</b>에 돌아 지워지지 않는다.
 */
final class ErrorResponseCustomizer implements OperationCustomizer {

    static final String SCHEMA_NAME = "ApiErrorResponse";
    static final String SCHEMA_REF = "#/components/schemas/" + SCHEMA_NAME;
    /** {@code @Valid} 본문 검증 실패 예시의 이름. 같은 400의 최상위 {@code message} 모양({@code VALIDATION_FAILED})과 나란히 둔다 */
    static final String FIELD_ERRORS_EXAMPLE = "VALIDATION_FAILED_FIELDS";
    /** 기존 응답의 단일 {@code example}을 {@code examples}로 옮길 때, 본문에서 {@code errorCode}를 못 읽으면 쓰는 이름 */
    static final String SINGLE_EXAMPLE_NAME = "example";

    /**
     * 응답에 {@code data}를 싣는 코드의 예시 {@code data}(선택지 4-3). 모양은 그 코드를 내는 예외 처리기가 정한다 —
     * {@code NICKNAME_CHANGE_COOLDOWN_ACTIVE}는 user-service {@code UserServiceExceptionHandler}의
     * {@code NicknameCooldownResponseData}(JSON 키는 {@code @JsonProperty}의 snake_case).
     */
    static final Map<ErrorCode, Map<String, Object>> EXAMPLE_DATA = Map.of(
            ErrorCode.NICKNAME_CHANGE_COOLDOWN_ACTIVE, orderedMap(
                    "remaining_days", 3,
                    "nickname_changeable_at", "2026-12-10T09:00:00"));

    private static final Map<String, String> FIELD_ERRORS_DATA = Map.of("{field}", "{검증 문구}");

    private static final String UNAUTHORIZED_REASON = "게이트웨이 인증 실패 — Authorization 토큰 없음 · 만료 · 위조";
    private static final String BAD_REQUEST_BODY_REASON = "본문이 JSON으로 읽히지 않거나 필드 타입이 맞지 않는다";
    private static final String BAD_REQUEST_PARAMETER_REASON = "경로 변수 · 쿼리 값의 타입이 맞지 않는다(예: 숫자 자리에 문자)";
    private static final String BAD_REQUEST_MISSING_REASON = "필수 쿼리 · 폼 필드가 없다";

    private static final Map<Integer, String> STATUS_DESCRIPTIONS = Map.of(
            400, "잘못된 요청",
            401, "인증 실패",
            403, "권한 없음",
            404, "대상 없음",
            409, "현재 상태와 충돌",
            500, "서버 오류",
            503, "일시적으로 처리할 수 없음");


    @Override
    public Operation customize(Operation operation, HandlerMethod handlerMethod) {
        if (handlerMethod == null) {
            return operation;
        }
        // 상태 → (예시 이름 → 예시). 상태는 숫자 순, 예시는 자동 → 선언 순
        Map<Integer, Map<String, ErrorExample>> byStatus = new TreeMap<>();

        if (isProtected(operation)) {
            add(byStatus, ErrorCode.UNAUTHORIZED.getCode(), ErrorExample.of(ErrorCode.UNAUTHORIZED), UNAUTHORIZED_REASON);
        }
        if (hasValidatedBody(handlerMethod)) {
            add(byStatus, FIELD_ERRORS_EXAMPLE, ErrorExample.fieldErrors(), null);
        }
        if (hasRequestBody(handlerMethod)) {
            add(byStatus, ErrorCode.BAD_REQUEST.getCode(), ErrorExample.of(ErrorCode.BAD_REQUEST), BAD_REQUEST_BODY_REASON);
        }
        if (hasConvertedParameter(handlerMethod)) {
            add(byStatus, ErrorCode.BAD_REQUEST.getCode(), ErrorExample.of(ErrorCode.BAD_REQUEST), BAD_REQUEST_PARAMETER_REASON);
        }
        if (hasRequiredRequestParam(handlerMethod)) {
            add(byStatus, ErrorCode.BAD_REQUEST.getCode(), ErrorExample.of(ErrorCode.BAD_REQUEST), BAD_REQUEST_MISSING_REASON);
        }
        for (ApiErrorCode declared : AnnotatedElementUtils.findMergedRepeatableAnnotations(
                handlerMethod.getMethod(), ApiErrorCode.class)) {
            ErrorCode code = declared.value();
            add(byStatus, code.getCode(), ErrorExample.of(code), declared.reason());
        }

        if (!byStatus.isEmpty()) {
            if (operation.getResponses() == null) {
                operation.setResponses(new ApiResponses());
            }
            byStatus.forEach((status, examples) -> merge(operation.getResponses(), status, examples));
        }
        return operation;
    }

    /** 오퍼레이션에 {@code security}가 없으면 전역 Bearer를 상속한다(보호). 빈 배열이면 공개다 */
    static boolean isProtected(Operation operation) {
        return operation.getSecurity() == null || !operation.getSecurity().isEmpty();
    }

    private static boolean hasValidatedBody(HandlerMethod handlerMethod) {
        for (MethodParameter parameter : handlerMethod.getMethodParameters()) {
            if (parameter.hasParameterAnnotation(RequestBody.class)
                    && (parameter.hasParameterAnnotation(Valid.class) || parameter.hasParameterAnnotation(Validated.class))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRequestBody(HandlerMethod handlerMethod) {
        for (MethodParameter parameter : handlerMethod.getMethodParameters()) {
            if (parameter.hasParameterAnnotation(RequestBody.class)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 경로 변수 · 쿼리 중 문자열에서 바꿔야 하는 타입({@code Long} 등). 컬렉션 · 배열은 원소 타입으로 본다({@code List<Long>}은 변환,
     * {@code List<String>}은 아니다). {@code Optional}은 벗겨서 본다
     */
    private static boolean hasConvertedParameter(HandlerMethod handlerMethod) {
        for (MethodParameter parameter : handlerMethod.getMethodParameters()) {
            if ((parameter.hasParameterAnnotation(PathVariable.class) || parameter.hasParameterAnnotation(RequestParam.class))
                    && !isWholeMap(parameter) && needsConversion(parameter)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 이름 없는 {@code Map} 파라미터 — Spring이 쿼리 · 경로 변수 전체를 맵으로 받는다
     * ({@code RequestParamMapMethodArgumentResolver} · {@code PathVariableMapMethodArgumentResolver}). 값 변환도 필수 판정도 없다
     */
    private static boolean isWholeMap(MethodParameter parameter) {
        if (!Map.class.isAssignableFrom(parameter.getParameterType())) {
            return false;
        }
        RequestParam requestParam = parameter.getParameterAnnotation(RequestParam.class);
        // Spring처럼 공백뿐인 이름은 이름 없음으로 본다
        if (requestParam != null) {
            return !StringUtils.hasText(requestParam.name()) && !StringUtils.hasText(requestParam.value());
        }
        PathVariable pathVariable = parameter.getParameterAnnotation(PathVariable.class);
        return pathVariable != null && !StringUtils.hasText(pathVariable.name())
                && !StringUtils.hasText(pathVariable.value());
    }

    private static boolean needsConversion(MethodParameter parameter) {
        ResolvableType type = ResolvableType.forMethodParameter(parameter);
        if (Optional.class.equals(type.resolve())) {
            type = type.getGeneric(0);
        }
        ResolvableType valueType = type.isArray() ? type.getComponentType()
                : type.asCollection() != ResolvableType.NONE ? type.asCollection().getGeneric(0)
                : type;
        Class<?> resolved = valueType.resolve();
        // 원소 타입을 모르면(raw 컬렉션) 문자열로 받는다 — 변환이 없다.
        // 이름 있는 Map은 문자열 → Map 변환기가 없어 400이 아니라 500(ConversionNotSupportedException)이다
        return resolved != null && !takesValueAsIs(resolved) && !Map.class.isAssignableFrom(resolved);
    }

    /**
     * 문자열을 변환 없이 받는 타입 — {@code String}이 대입되는 타입({@code String} · {@code CharSequence} · {@code Object} ·
     * 상한이 그런 타입 변수 등)과 Spring이 직접 바인딩하는 파트({@code MultipartFile} · {@code Part}).
     * 변환 실패(400 {@code BAD_REQUEST})가 없다
     */
    private static boolean takesValueAsIs(Class<?> type) {
        return type.isAssignableFrom(String.class) || type == MultipartFile.class || type == Part.class;
    }

    /**
     * 빠지면 400 {@code BAD_REQUEST}인 {@code @RequestParam} — {@code required}(기본값 true)이고 {@code defaultValue}가 없고
     * {@code Optional} · {@code @Nullable}이 아니다. Spring이 {@code MissingServletRequestParameterException} ·
     * {@code MissingServletRequestPartException}(둘 다 400)을 던지고 공통 처리기가 {@code BAD_REQUEST}로 바꾼다
     */
    private static boolean hasRequiredRequestParam(HandlerMethod handlerMethod) {
        for (MethodParameter parameter : handlerMethod.getMethodParameters()) {
            RequestParam requestParam = parameter.getParameterAnnotation(RequestParam.class);
            if (requestParam != null && !isWholeMap(parameter) && requestParam.required()
                    && ValueConstants.DEFAULT_NONE.equals(requestParam.defaultValue())
                    && !parameter.isOptional()) {
                return true;
            }
        }
        return false;
    }

    private static void add(Map<Integer, Map<String, ErrorExample>> byStatus, String name, ErrorExample example,
                            String reason) {
        ErrorExample existing = byStatus
                .computeIfAbsent(example.code().getStatus().getCode(), status -> new LinkedHashMap<>())
                .computeIfAbsent(name, key -> example);
        if (reason != null && !reason.isBlank() && !existing.reasons().contains(reason)) {
            existing.reasons().add(reason);
        }
    }

    /**
     * 같은 상태에 이미 응답이 있으면 덮지 않고 예시를 더한다.
     * <ul>
     *   <li>스키마가 없으면 {@value #SCHEMA_NAME}을 붙인다. 있으면 그대로 둔다</li>
     *   <li>단일 {@code example}은 {@code examples}로 옮긴다 — OpenAPI는 둘을 함께 두지 못한다. 명시한 {@code example(null)}은 지운다</li>
     *   <li>같은 이름의 예시가 이미 있으면 그것을 남긴다(옮기는 단일 예시 · 자동 · 선언 모두)</li>
     * </ul>
     */
    private static void merge(ApiResponses responses, int status, Map<String, ErrorExample> examples) {
        String key = String.valueOf(status);
        ApiResponse response = responses.get(key);
        if (response == null) {
            response = new ApiResponse().description(statusDescription(status, examples.keySet()));
            responses.addApiResponse(key, response);
        }
        if (response.getContent() == null) {
            response.setContent(new Content());
        }
        MediaType json = response.getContent().computeIfAbsent(
                org.springframework.http.MediaType.APPLICATION_JSON_VALUE, type -> new MediaType());
        if (json.getSchema() == null) {
            json.setSchema(new Schema<>().$ref(SCHEMA_REF));
        }
        if (json.getExample() != null || json.getExampleSetFlag()) {
            // 명시한 example(null)도 지운다 — 플래그가 남으면 직렬화에 "example": null이 examples와 함께 나온다
            Object single = json.getExample();
            if (!isJsonNull(single)) {
                String name = singleExampleName(single);
                if (json.getExamples() == null || !json.getExamples().containsKey(name)) {
                    json.addExamples(name, new Example().value(single));
                }
            }
            json.setExample(null);
            json.setExampleSetFlag(false);
        }
        examples.forEach((name, example) -> {
            if (json.getExamples() == null || !json.getExamples().containsKey(name)) {
                json.addExamples(name, example.toExample(name));
            }
        });
    }

    /**
     * 직렬화하면 JSON {@code null}인가 — Java {@code null}, 이름 없는 {@code @ExampleObject(value = "null")}의 {@code NullNode},
     * {@code RawValue("null")}, {@code @JsonValue}가 null인 객체. 옮기면 {@code value: null} 예시가 남는다
     */
    private static boolean isJsonNull(Object value) {
        try {
            // RawValue는 앞뒤 공백 · 줄바꿈까지 그대로 쓴다(" null\n"도 JSON null이다)
            return value == null || "null".equals(Json.mapper().writeValueAsString(value).strip());
        } catch (JsonProcessingException notSerializable) {
            return false;
        }
    }

    /**
     * 옮기는 단일 예시의 이름 — 본문에 {@code errorCode}가 있으면 그것, 없으면 {@value #SINGLE_EXAMPLE_NAME}.
     * 이름 없는 {@code @ExampleObject}의 값은 swagger-core가 JSON으로 읽은 Jackson 2 {@code JsonNode}라
     * {@code Map}과 함께 swagger의 {@link Json} 매퍼로 맵으로 바꿔 읽는다. 객체가 아니면(문자열 등) 이름을 정하지 못한다.
     */
    private static String singleExampleName(Object value) {
        try {
            Map<?, ?> body = Json.mapper().convertValue(value, Map.class);
            if (body != null && body.get("errorCode") instanceof String errorCode && !errorCode.isBlank()) {
                return errorCode;
            }
        } catch (IllegalArgumentException notAnObject) {
            // 객체가 아닌 예시 — 기본 이름을 쓴다
        }
        return SINGLE_EXAMPLE_NAME;
    }

    private static String statusDescription(int status, Set<String> exampleNames) {
        String description = STATUS_DESCRIPTIONS.getOrDefault(status, "오류");
        if (status == 400 && exampleNames.contains(FIELD_ERRORS_EXAMPLE)) {
            // Swagger UI 드롭다운에는 예시 이름이 아니라 summary가 보인다 — 화면에 보이는 말로 가리킨다
            return description + ". 본문 필드 검증 실패 예시만 data에 필드 → 문구 맵이 있다";
        }
        return description;
    }

    private static Map<String, Object> orderedMap(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private record ErrorExample(ErrorCode code, Object data, String summary, List<String> reasons) {

        static ErrorExample of(ErrorCode code) {
            return new ErrorExample(code, EXAMPLE_DATA.get(code), code.getCode(), new ArrayList<>());
        }

        static ErrorExample fieldErrors() {
            return new ErrorExample(ErrorCode.VALIDATION_FAILED, FIELD_ERRORS_DATA,
                    "VALIDATION_FAILED — 본문 필드 검증 실패(data에 필드별 문구)", new ArrayList<>());
        }

        Example toExample(String name) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", false);
            body.put("errorCode", code.getCode());
            body.put("message", code.getMessage());
            if (data != null) {
                body.put("data", data);
            }
            String exampleSummary = code == ErrorCode.VALIDATION_FAILED && !FIELD_ERRORS_EXAMPLE.equals(name)
                    ? "VALIDATION_FAILED — 요청 값 · 규칙 위반(최상위 message)"
                    : summary;
            Example example = new Example().summary(exampleSummary).value(body);
            if (!reasons.isEmpty()) {
                example.description(reasons.size() == 1
                        ? reasons.getFirst()
                        : String.join("\n", reasons.stream().map(reason -> "- " + reason).toList()));
            }
            return example;
        }
    }
}
