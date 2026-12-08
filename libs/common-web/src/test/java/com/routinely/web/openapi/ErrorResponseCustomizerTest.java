package com.routinely.web.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import com.routinely.core.exception.ErrorCode;
import com.fasterxml.jackson.databind.util.RawValue;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import jakarta.servlet.http.Part;
import jakarta.validation.Valid;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.MultipartFile;

@DisplayName("ErrorResponseCustomizer")
class ErrorResponseCustomizerTest {

    private final ErrorResponseCustomizer customizer = new ErrorResponseCustomizer();

    @Test
    @DisplayName("security가 없으면(전역 Bearer 상속) 401 UNAUTHORIZED가 붙는다")
    void inheritedSecurity_adds401() {
        Operation operation = customize(new Operation(), "noArgs");

        assertThat(exampleNames(operation, "401")).containsExactly("UNAUTHORIZED");
        assertThat(operation.getResponses()).containsOnlyKeys("401");
    }

    @Test
    @DisplayName("security: [](공개)이면 401이 붙지 않는다")
    void publicOperation_no401() {
        Operation operation = customize(new Operation().security(new ArrayList<>()), "noArgs");

        assertThat(operation.getResponses()).isNull();
    }

    @Test
    @DisplayName("Bearer를 명시한 operation도 보호 API다")
    void explicitBearer_adds401() {
        Operation operation = customize(
                new Operation().addSecurityItem(new SecurityRequirement().addList("bearerAuth")), "noArgs");

        assertThat(exampleNames(operation, "401")).containsExactly("UNAUTHORIZED");
    }

    @Test
    @DisplayName("@RequestBody @Valid는 400에 필드 맵 예시와 BAD_REQUEST 예시가 함께 붙는다")
    void validBody_addsFieldErrorsAndBadRequest() {
        Operation operation = customize(publicOperation(), "validBody", Body.class);

        assertThat(exampleNames(operation, "400")).containsExactly("VALIDATION_FAILED_FIELDS", "BAD_REQUEST");
        assertThat(body(operation, "400", "VALIDATION_FAILED_FIELDS"))
                .containsEntry("errorCode", "VALIDATION_FAILED")
                .containsEntry("data", Map.of("{field}", "{검증 문구}"));
        assertThat(body(operation, "400", "BAD_REQUEST")).doesNotContainKey("data");
        assertThat(operation.getResponses().get("400").getDescription())
                .contains("본문 필드 검증 실패 예시만 data에 필드 → 문구 맵")
                .doesNotContain(ErrorResponseCustomizer.FIELD_ERRORS_EXAMPLE);
    }

    @Test
    @DisplayName("@Valid 없는 본문은 BAD_REQUEST만 붙는다")
    void plainBody_addsBadRequestOnly() {
        Operation operation = customize(publicOperation(), "plainBody", Body.class);

        assertThat(exampleNames(operation, "400")).containsExactly("BAD_REQUEST");
        assertThat(operation.getResponses().get("400").getDescription()).doesNotContain("data");
    }

    @Test
    @DisplayName("Long 경로 변수는 BAD_REQUEST가 붙는다")
    void longPathVariable_addsBadRequest() {
        Operation operation = customize(publicOperation(), "longPath", Long.class);

        assertThat(exampleNames(operation, "400")).containsExactly("BAD_REQUEST");
        assertThat(operation.getResponses().get("400").getContent().get("application/json").getExamples()
                .get("BAD_REQUEST").getDescription()).contains("경로 변수");
    }

    @Test
    @DisplayName("문자열 · 문자열 목록 · 파일 파라미터는 타입 변환이 없어 BAD_REQUEST가 붙지 않는다")
    void stringParameters_noBadRequest() {
        Operation operation = customize(publicOperation(), "stringParameters",
                String.class, String.class, List.class, MultipartFile.class);

        assertThat(operation.getResponses()).isNull();
    }

    @Test
    @DisplayName("필수 쿼리(defaultValue 없음)는 빠지면 400이라 BAD_REQUEST가 붙는다")
    void requiredQuery_addsBadRequest() {
        Operation operation = customize(publicOperation(), "requiredQuery", String.class);

        assertThat(exampleNames(operation, "400")).containsExactly("BAD_REQUEST");
        assertThat(example(operation, "400", "BAD_REQUEST").getDescription()).contains("필수");
    }

    @Test
    @DisplayName("defaultValue · @Nullable · Optional 문자열 쿼리는 빠져도 400이 아니라 BAD_REQUEST가 붙지 않는다")
    void optionalQueries_noBadRequest() {
        Operation operation = customize(publicOperation(), "optionalQueries",
                String.class, String.class, Optional.class);

        assertThat(operation.getResponses()).isNull();
    }

    @Test
    @DisplayName("컬렉션 · 배열 · Optional은 원소 타입으로 본다 — Long이면 BAD_REQUEST가 붙는다")
    void convertedElementTypes_addBadRequest() {
        for (Object[] target : new Object[][]{{"longList", List.class}, {"longArray", Long[].class},
                {"optionalLong", Optional.class}}) {
            Operation operation = customize(publicOperation(), (String) target[0], (Class<?>) target[1]);

            assertThat(exampleNames(operation, "400")).as((String) target[0]).containsExactly("BAD_REQUEST");
            assertThat(example(operation, "400", "BAD_REQUEST").getDescription()).as((String) target[0])
                    .contains("타입");
        }
    }

    @Test
    @DisplayName("본문과 Long 경로 변수가 함께 있으면 BAD_REQUEST 예시 하나에 이유가 모인다")
    void bodyAndPath_mergesBadRequestReasons() {
        Operation operation = customize(publicOperation(), "bodyAndPath", Long.class, Body.class);

        Example example = example(operation, "400", "BAD_REQUEST");
        assertThat(example.getDescription()).contains("본문").contains("경로 변수").startsWith("- ");
    }

    @Test
    @DisplayName("선언한 코드는 ErrorCode의 상태 아래에 붙고, 같은 코드의 이유는 예시 하나에 모인다")
    void declared_groupsByStatusAndMergesReasons() {
        Operation operation = customize(publicOperation(), "declared");

        assertThat(operation.getResponses()).containsOnlyKeys("403", "404");
        assertThat(exampleNames(operation, "403")).containsExactly("FORBIDDEN", "NOT_CHALLENGE_MEMBER");
        assertThat(example(operation, "403", "FORBIDDEN").getDescription()).isEqualTo("- 이유 A\n- 이유 B");
        assertThat(example(operation, "404", "ROUTINE_NOT_FOUND").getDescription()).isNull();
        assertThat(body(operation, "403", "FORBIDDEN"))
                .containsEntry("success", false)
                .containsEntry("message", ErrorCode.FORBIDDEN.getMessage());
    }

    @Test
    @DisplayName("@Valid 본문에 VALIDATION_FAILED를 선언하면 400 아래 두 모양의 예시가 나란히 있다")
    void validBodyAndDeclaredValidation_twoShapes() {
        Operation operation = customize(publicOperation(), "validBodyAndRule", Body.class);

        assertThat(exampleNames(operation, "400"))
                .containsExactly("VALIDATION_FAILED_FIELDS", "BAD_REQUEST", "VALIDATION_FAILED");
        assertThat(body(operation, "400", "VALIDATION_FAILED")).doesNotContainKey("data");
        assertThat(example(operation, "400", "VALIDATION_FAILED").getSummary()).contains("최상위 message");
        assertThat(example(operation, "400", "VALIDATION_FAILED_FIELDS").getSummary()).contains("data");
    }

    @Test
    @DisplayName("data를 싣는 코드는 예시 표의 data가 붙는다(쿨다운)")
    void cooldown_hasExampleData() {
        Operation operation = customize(publicOperation(), "cooldown");

        assertThat(body(operation, "409", "NICKNAME_CHANGE_COOLDOWN_ACTIVE"))
                .extractingByKey("data")
                .isEqualTo(Map.of("remaining_days", 3, "nickname_changeable_at", "2026-12-10T09:00:00"));
    }

    @Test
    @DisplayName("data가 있는 예시는 본문 필드 검증과 예시 표의 코드뿐이다")
    void dataOnlyOnFieldErrorsAndTableCodes() {
        for (String method : List.of("declared", "cooldown")) {
            Operation operation = customize(new Operation(), method);
            operation.getResponses().forEach((status, response) -> examples(response).forEach((name, example) -> {
                @SuppressWarnings("unchecked")
                Map<String, Object> value = (Map<String, Object>) example.getValue();
                boolean expectsData = name.equals(ErrorResponseCustomizer.FIELD_ERRORS_EXAMPLE)
                        || ErrorResponseCustomizer.EXAMPLE_DATA.containsKey(ErrorCode.valueOf(name));
                assertThat(value.containsKey("data")).as(status + " " + name).isEqualTo(expectsData);
            }));
        }
    }

    @Test
    @DisplayName("모든 예시는 공통 실패 스키마를 가리키고, 응답 상태는 예시 errorCode의 상태와 같다")
    void everyExample_refsSchemaAndMatchesStatus() {
        Operation operation = customize(new Operation(), "everything", Long.class, Body.class);

        operation.getResponses().forEach((status, response) -> {
            MediaType json = response.getContent().get("application/json");
            assertThat(json.getSchema().get$ref()).isEqualTo(ErrorResponseCustomizer.SCHEMA_REF);
            examples(response).values().forEach(example -> {
                @SuppressWarnings("unchecked")
                String errorCode = (String) ((Map<String, Object>) example.getValue()).get("errorCode");
                assertThat(ErrorCode.valueOf(errorCode).getStatus().getCode()).isEqualTo(Integer.parseInt(status));
            });
        });
        assertThat(operation.getResponses()).containsOnlyKeys("400", "401", "403", "404", "409", "503");
    }

    @Test
    @DisplayName("같은 상태에 응답이 이미 있으면 덮지 않고 예시를 더한다")
    void existingResponse_merged() {
        ApiResponse existing = new ApiResponse().description("기존").content(new Content()
                .addMediaType("application/json", new MediaType().addExamples("OTHER", new Example().value("x"))));
        Operation operation = customize(new Operation().security(new ArrayList<>())
                .responses(new ApiResponses().addApiResponse("200", new ApiResponse().description("OK"))
                        .addApiResponse("403", existing)), "declared");

        assertThat(operation.getResponses().get("403").getDescription()).isEqualTo("기존");
        assertThat(exampleNames(operation, "403")).containsExactly("OTHER", "FORBIDDEN", "NOT_CHALLENGE_MEMBER");
        assertThat(operation.getResponses()).containsKey("200");
    }

    @Test
    @DisplayName("기존 응답에 스키마가 없으면 공통 실패 스키마를 붙이고, 있으면 그대로 둔다")
    void existingResponse_schemaFilledOnlyWhenMissing() {
        Schema<?> own = new Schema<>().$ref("#/components/schemas/Own");
        Operation operation = customize(publicOperation().responses(new ApiResponses()
                .addApiResponse("403", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", new MediaType())))
                .addApiResponse("404", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", new MediaType().schema(own))))), "declared");

        assertThat(operation.getResponses().get("403").getContent().get("application/json").getSchema().get$ref())
                .isEqualTo(ErrorResponseCustomizer.SCHEMA_REF);
        assertThat(operation.getResponses().get("404").getContent().get("application/json").getSchema())
                .isSameAs(own);
    }

    @Test
    @DisplayName("기존 응답의 단일 example은 examples로 옮긴다 — 이름은 본문의 errorCode, 없으면 example")
    void existingSingleExample_movedToExamples() {
        Map<String, Object> single = Map.of("success", false, "errorCode", "CHALLENGE_NOT_FOUND");
        Operation operation = customize(publicOperation().responses(new ApiResponses()
                .addApiResponse("403", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", new MediaType().example("문자열 예시"))))
                .addApiResponse("404", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", new MediaType().example(single))))), "declared");

        MediaType forbidden = operation.getResponses().get("403").getContent().get("application/json");
        assertThat(forbidden.getExample()).isNull();
        assertThat(forbidden.getExampleSetFlag()).isFalse();
        assertThat(exampleNames(operation, "403"))
                .containsExactly(ErrorResponseCustomizer.SINGLE_EXAMPLE_NAME, "FORBIDDEN", "NOT_CHALLENGE_MEMBER");
        assertThat(example(operation, "403", ErrorResponseCustomizer.SINGLE_EXAMPLE_NAME).getValue())
                .isEqualTo("문자열 예시");
        assertThat(exampleNames(operation, "404")).containsExactly("CHALLENGE_NOT_FOUND", "ROUTINE_NOT_FOUND");
        assertThat(example(operation, "404", "CHALLENGE_NOT_FOUND").getValue()).isEqualTo(single);
    }

    @Test
    @DisplayName("같은 이름의 예시가 이미 있으면 덮지 않는다")
    void existingSameNameExample_kept() {
        Example own = new Example().summary("직접 쓴 예시").value("x");
        Operation operation = customize(publicOperation().responses(new ApiResponses()
                .addApiResponse("403", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", new MediaType().addExamples("FORBIDDEN", own))))),
                "declared");

        assertThat(example(operation, "403", "FORBIDDEN")).isSameAs(own);
        assertThat(exampleNames(operation, "403")).containsExactly("FORBIDDEN", "NOT_CHALLENGE_MEMBER");
    }

    @Test
    @DisplayName("이름 없는 @ExampleObject 값(Jackson JsonNode)도 본문의 errorCode로 이름을 정한다")
    void existingJsonNodeExample_namedByErrorCode() throws Exception {
        Object node = Json.mapper().readTree("{\"success\":false,\"errorCode\":\"UNAUTHORIZED\",\"message\":\"직접\"}");
        Operation operation = customize(new Operation().responses(new ApiResponses()
                .addApiResponse("401", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", new MediaType().example(node))))), "noArgs");

        assertThat(exampleNames(operation, "401")).containsExactly("UNAUTHORIZED");
        assertThat(example(operation, "401", "UNAUTHORIZED").getValue()).isSameAs(node);
    }

    @Test
    @DisplayName("명시한 example(null)은 지운다 — 직렬화에 example: null이 examples와 함께 남지 않는다")
    void explicitNullExample_cleared() throws Exception {
        MediaType explicitNull = new MediaType().example(null);
        // 전제: 이 매퍼는 플래그가 선 null 예시를 "example": null로 쓴다(swagger MediaTypeSerializer)
        assertThat(Json.mapper().writeValueAsString(explicitNull)).contains("\"example\":null");
        Operation operation = customize(publicOperation().responses(new ApiResponses()
                .addApiResponse("403", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", explicitNull)))), "declared");

        assertThat(explicitNull.getExampleSetFlag()).isFalse();
        assertThat(exampleNames(operation, "403")).containsExactly("FORBIDDEN", "NOT_CHALLENGE_MEMBER");
        String serialized = Json.mapper().writeValueAsString(explicitNull);
        assertThat(serialized).doesNotContain("\"example\"").contains("\"examples\"");
    }

    @Test
    @DisplayName("단일 example을 옮길 때 같은 이름의 예시가 이미 있으면 그것을 남긴다")
    void existingSingleExample_doesNotOverwriteSameName() {
        Example own = new Example().summary("이름 있는 예시").value(Map.of("errorCode", "FORBIDDEN", "message", "A"));
        MediaType both = new MediaType().addExamples("FORBIDDEN", own);
        both.setExample(Map.of("errorCode", "FORBIDDEN", "message", "B"));
        Operation operation = customize(publicOperation().responses(new ApiResponses()
                .addApiResponse("403", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", both)))), "declared");

        assertThat(example(operation, "403", "FORBIDDEN")).isSameAs(own);
        assertThat(both.getExample()).isNull();
        assertThat(both.getExampleSetFlag()).isFalse();
    }

    @Test
    @DisplayName("이름 없는 Map 파라미터(쿼리 · 경로 변수 전체)는 변환 · 필수 판정이 없어 BAD_REQUEST가 붙지 않는다")
    void wholeMapParameters_noBadRequest() {
        Operation operation = customize(publicOperation(), "wholeMaps", Map.class, MultiValueMap.class, Map.class);

        assertThat(operation.getResponses()).isNull();
    }

    @Test
    @DisplayName("이름이 공백뿐인 Map도 Spring처럼 이름 없는 Map으로 본다")
    void blankNamedMaps_treatedAsWholeMap() {
        Operation operation = customize(publicOperation(), "blankNamedMaps", Map.class, Map.class);

        assertThat(operation.getResponses()).isNull();
    }

    @Test
    @DisplayName("이름 있는 Map은 변환 실패 400이 없다(변환기가 없어 500) — 필수 누락 400만 붙는다")
    void namedMap_onlyMissingBadRequest() {
        Operation required = customize(publicOperation(), "requiredNamedMap", Map.class);
        Operation optional = customize(publicOperation(), "optionalNamedMap", Map.class);

        assertThat(exampleNames(required, "400")).containsExactly("BAD_REQUEST");
        assertThat(example(required, "400", "BAD_REQUEST").getDescription()).contains("필수").doesNotContain("타입");
        assertThat(optional.getResponses()).isNull();
    }

    @Test
    @DisplayName("Optional<?> · Optional<? super String>은 문자열을 그대로 받아 BAD_REQUEST가 붙지 않는다")
    void objectBoundOptionals_noBadRequest() {
        assertThat(customize(publicOperation(), "optionalAny", Optional.class).getResponses()).isNull();
        assertThat(customize(publicOperation(), "optionalSuperString", Optional.class).getResponses()).isNull();
    }

    @Test
    @DisplayName("상위 컨트롤러의 제네릭 쿼리는 하위 컨트롤러가 정한 타입으로 판정한다")
    void inheritedGenericParameter_resolvedByHandlerClass() throws NoSuchMethodException {
        Operation asString = customizer.customize(publicOperation(), new HandlerMethod(new StringQueryController(),
                GenericQueryController.class.getDeclaredMethod("query", Object.class)));
        Operation asLong = customizer.customize(publicOperation(), new HandlerMethod(new LongQueryController(),
                GenericQueryController.class.getDeclaredMethod("query", Object.class)));

        assertThat(asString.getResponses()).isNull();
        assertThat(exampleNames(asLong, "400")).containsExactly("BAD_REQUEST");
    }

    @Test
    @DisplayName("String이 대입되는 타입(CharSequence · 그 목록 · 상한이 CharSequence인 타입 변수)은 BAD_REQUEST가 붙지 않는다")
    void stringAssignableTypes_noBadRequest() {
        assertThat(customize(publicOperation(), "charSequence", CharSequence.class).getResponses()).isNull();
        assertThat(customize(publicOperation(), "charSequenceList", List.class).getResponses()).isNull();
        assertThat(customize(publicOperation(), "boundedTypeVariable", CharSequence.class).getResponses()).isNull();
    }

    @Test
    @DisplayName("선택 Part · List<Part>는 Spring이 파트를 직접 바인딩해 BAD_REQUEST가 붙지 않는다")
    void optionalParts_noBadRequest() {
        assertThat(customize(publicOperation(), "optionalParts", Part.class, List.class).getResponses()).isNull();
    }

    @Test
    @DisplayName("직렬화 결과가 null인 예시(앞뒤 공백이 있는 RawValue(\" null\\n\"))도 옮기지 않고 지운다")
    void rawNullExample_dropped() {
        MediaType rawNull = new MediaType().example(new RawValue(" null\n"));
        Operation operation = customize(publicOperation().responses(new ApiResponses()
                .addApiResponse("403", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", rawNull)))), "declared");

        assertThat(exampleNames(operation, "403")).containsExactly("FORBIDDEN", "NOT_CHALLENGE_MEMBER");
        assertThat(rawNull.getExample()).isNull();
    }

    @Test
    @DisplayName("이름 없는 @ExampleObject(value = \"null\")의 JSON null은 옮기지 않고 지운다")
    void jsonNullExample_dropped() throws Exception {
        MediaType jsonNull = new MediaType().example(Json.mapper().readTree("null"));
        Operation operation = customize(publicOperation().responses(new ApiResponses()
                .addApiResponse("403", new ApiResponse().description("기존").content(new Content()
                        .addMediaType("application/json", jsonNull)))), "declared");

        assertThat(exampleNames(operation, "403")).containsExactly("FORBIDDEN", "NOT_CHALLENGE_MEMBER");
        assertThat(jsonNull.getExample()).isNull();
        assertThat(jsonNull.getExampleSetFlag()).isFalse();
    }

    @Test
    @DisplayName("핸들러 메서드가 없으면 그대로 둔다")
    void nullHandlerMethod_unchanged() {
        Operation operation = new Operation();

        assertThat(customizer.customize(operation, null).getResponses()).isNull();
    }

    private Operation customize(Operation operation, String methodName, Class<?>... parameterTypes) {
        try {
            HandlerMethod handlerMethod = new HandlerMethod(new SampleController(),
                    SampleController.class.getDeclaredMethod(methodName, parameterTypes));
            return customizer.customize(operation, handlerMethod);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Operation publicOperation() {
        return new Operation().security(new ArrayList<>());
    }

    private static List<String> exampleNames(Operation operation, String status) {
        return List.copyOf(examples(operation.getResponses().get(status)).keySet());
    }

    private static Map<String, Example> examples(ApiResponse response) {
        return response.getContent().get("application/json").getExamples();
    }

    private static Example example(Operation operation, String status, String name) {
        return examples(operation.getResponses().get(status)).get(name);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> body(Operation operation, String status, String name) {
        return (Map<String, Object>) example(operation, status, name).getValue();
    }

    record Body(String title) {
    }

    @SuppressWarnings("unused")
    static class SampleController {

        void noArgs() {
        }

        void validBody(@RequestBody @Valid Body body) {
        }

        void plainBody(@RequestBody Body body) {
        }

        void longPath(@PathVariable Long id) {
        }

        void stringParameters(@PathVariable String date, @RequestParam(required = false) String query,
                              @RequestParam(required = false) List<String> codes,
                              @RequestParam(required = false) MultipartFile file) {
        }

        void requiredQuery(@RequestParam String query) {
        }

        void optionalQueries(@RequestParam(defaultValue = "0") String page, @RequestParam @Nullable String keyword,
                             @RequestParam Optional<String> sort) {
        }

        void longList(@RequestParam(required = false) List<Long> ids) {
        }

        void longArray(@RequestParam(required = false) Long[] ids) {
        }

        void optionalLong(@RequestParam Optional<Long> id) {
        }

        void wholeMaps(@RequestParam Map<String, Long> query, @RequestParam MultiValueMap<String, Long> multi,
                       @PathVariable Map<String, Long> paths) {
        }

        void blankNamedMaps(@RequestParam(" ") Map<String, Long> query, @PathVariable(" ") Map<String, Long> paths) {
        }

        void requiredNamedMap(@RequestParam("filter") Map<String, String> filter) {
        }

        void optionalNamedMap(@RequestParam(value = "filter", required = false) Map<String, String> filter) {
        }

        void optionalAny(@RequestParam Optional<?> value) {
        }

        void charSequence(@RequestParam(required = false) CharSequence value) {
        }

        void optionalParts(@RequestParam(required = false) Part part,
                           @RequestParam(required = false) List<Part> parts) {
        }

        void charSequenceList(@RequestParam(required = false) List<CharSequence> values) {
        }

        <T extends CharSequence & Serializable> void boundedTypeVariable(@RequestParam(required = false) T value) {
        }

        void optionalSuperString(@RequestParam Optional<? super String> value) {
        }

        void bodyAndPath(@PathVariable Long id, @RequestBody Body body) {
        }

        @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "이유 A")
        @ApiErrorCode(value = ErrorCode.NOT_CHALLENGE_MEMBER)
        @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "이유 B")
        @ApiErrorCode(ErrorCode.ROUTINE_NOT_FOUND)
        void declared() {
        }

        @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "유효하지 않은 카테고리")
        void validBodyAndRule(@RequestBody @Valid Body body) {
        }

        @ApiErrorCode(ErrorCode.NICKNAME_CHANGE_COOLDOWN_ACTIVE)
        void cooldown() {
        }

        @ApiErrorCode(ErrorCode.FORBIDDEN)
        @ApiErrorCode(ErrorCode.ROUTINE_NOT_FOUND)
        @ApiErrorCode(ErrorCode.EXECUTION_ALREADY_COMPLETED)
        @ApiErrorCode(ErrorCode.SERVICE_UNAVAILABLE)
        @ApiErrorCode(ErrorCode.VALIDATION_FAILED)
        void everything(@PathVariable Long id, @RequestBody @Valid Body body) {
        }
    }

    @SuppressWarnings("unused")
    abstract static class GenericQueryController<T> {

        void query(@RequestParam(required = false) T value) {
        }
    }

    static class StringQueryController extends GenericQueryController<String> {
    }

    static class LongQueryController extends GenericQueryController<Long> {
    }
}
