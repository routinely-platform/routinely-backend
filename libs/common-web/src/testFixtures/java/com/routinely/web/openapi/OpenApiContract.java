package com.routinely.web.openapi;

import com.routinely.core.exception.ErrorCode;
import io.swagger.v3.parser.OpenAPIV3Parser;
import io.swagger.v3.parser.core.models.ParseOptions;
import io.swagger.v3.parser.core.models.SwaggerParseResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import jakarta.servlet.http.Part;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.core.MethodParameter;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 서비스 OpenAPI 명세의 계약 검사(#201) — 생성 · 유효성 · 정규화 · 기준 스냅샷 비교.
 *
 * <p>user · routine · challenge의 {@code OpenApiContractTest}가 공유한다. 스냅샷 위치와 갱신 모드는
 * Gradle이 시스템 속성으로 넘긴다(루트 {@code build.gradle}). 갱신:
 * {@code ./gradlew :services:{서비스}:test --tests '*OpenApiContractTest' -Popenapi.update=true}
 *
 * <h2>정규화 — 지우는 것과 남기는 것</h2>
 * <ul>
 *   <li>지운다: 최상위 {@code servers}(테스트마다 랜덤 포트가 들어간다. 대신 정규화 전에 {@code /}인지 따로 본다)</li>
 *   <li>정렬한다(<b>위치로 판단</b>): 객체 키 · 경로 · 오퍼레이션의 {@code parameters}({@code in}, {@code name} 순.
 *       {@code $ref} 항목은 ref 문자열) · 스키마의 {@code required} · 오퍼레이션의 {@code tags}</li>
 *   <li>손대지 않는다: 예시 데이터({@code example} · {@code examples} · {@code default} · {@code const}) 안의 배열</li>
 *   <li>원래 순서를 둔다: 최상위 {@code tags}(UI 섹션 순서) · {@code enum}(UI 표시 순서) · 그 밖의 배열</li>
 *   <li>그대로 남는다: 타입 · {@code format} · {@code required} · {@code security} · {@code operationId} · {@code info.version}</li>
 * </ul>
 */
public final class OpenApiContract {

    static final String SNAPSHOT_DIR_PROPERTY = "openapi.snapshot.dir";
    static final String UPDATE_PROPERTY = "openapi.snapshot.update";
    private static final String UPDATE_HINT =
            "의도한 변경이면 ./gradlew :services:%s:test --tests '*OpenApiContractTest' -Popenapi.update=true 로 스냅샷을 갱신하고 diff를 커밋한다.";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private OpenApiContract() {
    }

    /** 실제 포트로 떠 있는 서비스에 GET 한다. {@code gatewaySecret}이 null이면 시크릿 헤더를 붙이지 않는다. */
    public static HttpResponse<String> get(int port, String path, String gatewaySecret) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (gatewaySecret != null) {
            request.header("X-Gateway-Secret", gatewaySecret);
        }
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * 원본 명세를 검사하고 정규화본을 {@code build/openapi/{서비스}.json}에 쓴 뒤 기준 스냅샷과 비교한다.
     * 갱신 모드에서는 비교 대신 스냅샷을 덮어쓴다.
     */
    public static void verifyAgainstSnapshot(String serviceName, String rawJson) {
        JsonNode raw = MAPPER.readTree(rawJson);
        assertServersIsGatewayOrigin(raw);
        assertValidOpenApi("원본", rawJson);

        String normalized = normalize(raw);
        assertValidOpenApi("정규화본", normalized);
        Path generated = write(Path.of("build", "openapi", serviceName + ".json"), normalized);

        Path snapshot = snapshotDir().resolve(serviceName + ".json");
        if (Boolean.getBoolean(UPDATE_PROPERTY)) {
            write(snapshot, normalized);
            return;
        }
        if (!Files.exists(snapshot)) {
            throw new AssertionError("기준 스냅샷이 없다: " + snapshot + "\n" + UPDATE_HINT.formatted(serviceName));
        }
        String expected = read(snapshot).replace("\r\n", "\n");
        if (!expected.equals(normalized)) {
            throw new AssertionError("""
                    OpenAPI 명세가 기준 스냅샷과 다르다.
                      기준: %s
                      생성: %s
                    %s""".formatted(snapshot, generated.toAbsolutePath(), UPDATE_HINT.formatted(serviceName)));
        }
    }

    /** 신뢰 헤더({@code X-User-Id} · {@code X-Gateway-Secret})가 어느 오퍼레이션의 입력에도 없는지 본다. */
    public static void assertNoTrustedHeaderParameters(String rawJson) {
        List<String> found = new ArrayList<>();
        for (Map.Entry<String, JsonNode> path : MAPPER.readTree(rawJson).path("paths").properties()) {
            for (Map.Entry<String, JsonNode> operation : path.getValue().properties()) {
                for (JsonNode parameter : operation.getValue().path("parameters")) {
                    String name = parameter.path("name").asString();
                    if ("header".equals(parameter.path("in").asString())
                            && (name.equalsIgnoreCase("X-User-Id") || name.equalsIgnoreCase("X-Gateway-Secret"))) {
                        found.add(operation.getKey().toUpperCase() + " " + path.getKey() + " " + name);
                    }
                }
            }
        }
        if (!found.isEmpty()) {
            throw new AssertionError("신뢰 헤더가 명세 입력에 남아 있다: " + found);
        }
    }

    /**
     * 오퍼레이션의 실효 security를 돌려준다. 오퍼레이션에 {@code security}가 없으면 전역 값을 상속한다.
     *
     * @return 요구 스킴 이름 목록. 빈 목록은 {@code security: []}(공개)
     */
    public static List<String> effectiveSecurity(String rawJson, String method, String path) {
        JsonNode root = MAPPER.readTree(rawJson);
        JsonNode operation = root.path("paths").path(path).path(method.toLowerCase());
        if (operation.isMissingNode()) {
            throw new AssertionError("명세에 오퍼레이션이 없다: " + method + " " + path);
        }
        JsonNode security = operation.has("security") ? operation.get("security") : root.path("security");
        List<String> schemes = new ArrayList<>();
        security.forEach(requirement -> requirement.propertyNames().forEach(schemes::add));
        return schemes;
    }

    /** 오퍼레이션의 성공(2xx) 응답 상태 코드 목록. 생성 API가 201로 적혔는지 본다(springdoc은 ResponseEntity.status를 못 읽는다). */
    public static List<String> successResponseCodes(String rawJson, String method, String path) {
        return responseCodes(rawJson, method, path).stream().filter(code -> code.startsWith("2")).toList();
    }

    /**
     * 오류 응답이 {@link ErrorCode}와 맞는지 본다(#219).
     * <ul>
     *   <li>실패 스키마 {@code ApiErrorResponse}가 등록돼 있고({@code type: object}, 필수는 정확히 {@code success} ·
     *       {@code errorCode} · {@code message}), 예시는 인라인 {@code value}만 쓰며({@code $ref} · {@code externalValue} 금지),
     *       모든 오류 응답이 JSON 예시로 그것을 가리킨다</li>
     *   <li>예시의 {@code errorCode}는 {@link ErrorCode} 이름이고, 응답 상태는 그 코드의 상태와 같다</li>
     *   <li>예시 이름은 본문의 {@code errorCode}다. 본문 필드 검증 예시({@code VALIDATION_FAILED_FIELDS})만
     *       {@code VALIDATION_FAILED}다</li>
     *   <li>{@code success}는 {@code false}, {@code message}는 그 코드의 기본 문구다(선택지 4-1)</li>
     *   <li>{@code data}가 있는 예시는 본문 필드 검증 예시(필드 → 문구 맵)와 예시 {@code data} 표의 코드(표의 값)뿐이다
     *       (선택지 4-2 · 4-3)</li>
     * </ul>
     */
    public static void assertErrorResponsesMatchErrorCode(String rawJson) {
        JsonNode root = MAPPER.readTree(rawJson);
        JsonNode schema = root.path("components").path("schemas").path(ErrorResponseCustomizer.SCHEMA_NAME);
        if (schema.isMissingNode()) {
            throw new AssertionError("실패 스키마가 등록되지 않았다: " + ErrorResponseCustomizer.SCHEMA_NAME);
        }
        // 등록 뒤 다른 Customizer가 덮어써도 생성된 명세에서 잡는다(소스 정의는 OpenApiAutoConfigurationTest가 본다).
        // allOf · 속성 내부 제약 변경은 보지 않는다 — 스냅샷 diff로 본다
        List<String> requiredList = new ArrayList<>();
        schema.path("required").forEach(field -> requiredList.add(field.asString()));
        Set<String> required = new HashSet<>(requiredList);
        // JSON Schema의 required는 원소가 고유해야 한다 — Set으로만 비교하면 중복이 사라져 통과한다
        if (!required.equals(ERROR_SCHEMA_REQUIRED) || requiredList.size() != required.size()) {
            throw new AssertionError("실패 스키마의 필수 필드가 다르다. 필요: " + ERROR_SCHEMA_REQUIRED + " / 실제: " + requiredList);
        }
        if (!isObjectType(schema)) {
            throw new AssertionError("실패 스키마의 type이 object가 아니다: " + schema.path("type") + " " + schema.path("types"));
        }
        Set<String> codeNames = new HashSet<>();
        for (ErrorCode code : ErrorCode.values()) {
            codeNames.add(code.getCode());
        }
        List<String> problems = new ArrayList<>();
        forEachOperation(root, (label, operation) -> {
            for (Map.Entry<String, JsonNode> response : operation.path("responses").properties()) {
                String status = response.getKey();
                if (status.startsWith("2")) {
                    continue;
                }
                // 응답 수준 $ref(components.responses)는 아래 content 검사를 건너뛴 다른 정의를 가리킬 수 있다
                if (response.getValue().has("$ref")) {
                    problems.add(label + " " + status + ": 오류 응답에 $ref를 쓰지 않는다(인라인 content만)");
                    continue;
                }
                JsonNode json = response.getValue().path("content").path("application/json");
                if (!ErrorResponseCustomizer.SCHEMA_REF.equals(json.path("schema").path("$ref").asString())) {
                    problems.add(label + " " + status + ": 실패 스키마를 가리키지 않는다");
                }
                if (json.path("examples").isEmpty()) {
                    problems.add(label + " " + status + ": 예시가 없다");
                }
                for (Map.Entry<String, JsonNode> example : json.path("examples").properties()) {
                    JsonNode value = example.getValue().path("value");
                    String errorCode = value.path("errorCode").asString();
                    String where = label + " " + status + " " + example.getKey();
                    // 검사는 인라인 value만 읽는다. 참조 · 외부 예시가 함께 있으면 다른 본문을 가리켜도 통과하므로 막는다
                    if (example.getValue().has("$ref") || example.getValue().has("externalValue")) {
                        problems.add(where + ": 예시에 $ref · externalValue를 쓰지 않는다(인라인 value만)");
                        continue;
                    }
                    if (!codeNames.contains(errorCode)) {
                        problems.add(where + ": ErrorCode에 없는 errorCode " + errorCode);
                        continue;
                    }
                    ErrorCode code = ErrorCode.valueOf(errorCode);
                    if (code.getStatus().getCode() != Integer.parseInt(status)) {
                        problems.add(where + ": 응답 상태와 " + errorCode + "의 상태(" + code.getStatus().getCode() + ")가 다르다");
                    }
                    boolean fieldErrors = example.getKey().equals(ErrorResponseCustomizer.FIELD_ERRORS_EXAMPLE);
                    String expectedCode = fieldErrors ? ErrorCode.VALIDATION_FAILED.getCode() : example.getKey();
                    if (!expectedCode.equals(errorCode)) {
                        problems.add(where + ": 예시 이름과 본문 errorCode(" + errorCode + ")가 다르다");
                    }
                    if (!value.path("success").isBoolean() || value.path("success").asBoolean()) {
                        problems.add(where + ": success가 false가 아니다");
                    }
                    if (!code.getMessage().equals(value.path("message").asString())) {
                        problems.add(where + ": message가 " + errorCode + "의 기본 문구가 아니다");
                    }
                    checkData(where, value, code, fieldErrors, problems);
                }
            }
        });
        if (!problems.isEmpty()) {
            throw new AssertionError("오류 응답이 ErrorCode와 맞지 않는다:\n" + String.join("\n", problems));
        }
    }

    /**
     * {@code data} — 본문 필드 검증 예시는 필드 → 문구(문자열) 맵, {@link ErrorResponseCustomizer#EXAMPLE_DATA}의 코드는
     * 표의 값 그대로, 나머지는 없어야 한다.
     */
    private static void checkData(String where, JsonNode value, ErrorCode code, boolean fieldErrors,
                                  List<String> problems) {
        JsonNode data = value.path("data");
        Map<String, Object> expected = ErrorResponseCustomizer.EXAMPLE_DATA.get(code);
        if (fieldErrors) {
            if (!data.isObject() || data.isEmpty()
                    || data.properties().stream().anyMatch(field -> !field.getValue().isString())) {
                problems.add(where + ": data가 필드 → 문구(문자열) 맵이 아니다: " + data);
            }
        } else if (expected != null) {
            if (!MAPPER.valueToTree(expected).equals(data)) {
                problems.add(where + ": data가 EXAMPLE_DATA와 다르다: " + data);
            }
        } else if (value.has("data")) {
            problems.add(where + ": data가 있으면 안 된다");
        }
    }

    /**
     * 명세의 오류 응답을 <b>핸들러 메서드에서 따로 계산한 기대값</b>과 비교한다(#219). 자동 추가 누락과 선언 누락을 잡는다.
     *
     * <p>기대값은 명세가 아니라 코드에서 정한다 — Customizer가 판정을 잘못해도 같이 틀리지 않게.
     * <ul>
     *   <li>401 {@code UNAUTHORIZED} — {@code publicEndpoints}(게이트웨이 공개 경로, {@code "POST /api/v1/auth/login"} 꼴)에
     *       없으면 있어야 한다. 공개 API에는 {@code @ApiErrorCode(UNAUTHORIZED)}를 선언했을 때만 있다</li>
     *   <li>400 {@code VALIDATION_FAILED_FIELDS} — {@code @RequestBody @Valid}가 있을 때만</li>
     *   <li>400 {@code BAD_REQUEST} — JSON 본문, 타입 변환이 필요한 경로 변수 · 쿼리(컬렉션은 원소 타입), 필수 쿼리가
     *       있을 때(또는 선언했을 때)만</li>
     *   <li>선언한 {@code @ApiErrorCode}마다 그 상태 아래 같은 이름의 예시</li>
     *   <li>{@code /api/v1} 핸들러와 명세 operation이 하나씩 맞는다</li>
     * </ul>
     */
    public static void assertErrorResponsesMatchHandlers(String rawJson, RequestMappingHandlerMapping handlerMapping,
                                                         Set<String> publicEndpoints) {
        JsonNode paths = MAPPER.readTree(rawJson).path("paths");
        List<String> problems = new ArrayList<>();
        Set<String> handled = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : handlerMapping.getHandlerMethods().entrySet()) {
            for (String path : entry.getKey().getPatternValues()) {
                if (!path.startsWith("/api/v1/")) {
                    continue;
                }
                for (RequestMethod method : entry.getKey().getMethodsCondition().getMethods()) {
                    String label = method.name() + " " + path;
                    handled.add(label);
                    JsonNode operation = paths.path(path).path(method.name().toLowerCase());
                    if (operation.isMissingNode()) {
                        problems.add(label + ": 명세에 operation이 없다");
                        continue;
                    }
                    checkHandler(label, operation, entry.getValue(), publicEndpoints.contains(label), problems);
                }
            }
        }
        Set<String> documented = new TreeSet<>();
        forEachOperation(MAPPER.readTree(rawJson), (label, operation) -> documented.add(label));
        if (!handled.equals(documented)) {
            problems.add("핸들러와 명세 operation이 다르다. 핸들러: " + handled + " / 명세: " + documented);
        }
        if (!problems.isEmpty()) {
            throw new AssertionError("오류 응답이 핸들러와 맞지 않는다:\n" + String.join("\n", problems));
        }
    }

    private static void checkHandler(String label, JsonNode operation, HandlerMethod handler, boolean isPublic,
                                     List<String> problems) {
        Set<ErrorCode> declared = new LinkedHashSet<>();
        AnnotatedElementUtils.findMergedRepeatableAnnotations(handler.getMethod(), ApiErrorCode.class)
                .forEach(annotation -> declared.add(annotation.value()));

        boolean validatedBody = false;
        boolean requestBody = false;
        boolean convertedParameter = false;
        for (MethodParameter parameter : handler.getMethodParameters()) {
            if (parameter.hasParameterAnnotation(RequestBody.class)) {
                requestBody = true;
                validatedBody |= parameter.hasParameterAnnotation(Valid.class)
                        || parameter.hasParameterAnnotation(Validated.class);
            }
            if (bindsAllValues(parameter)) {
                // 이름 없는 Map — 쿼리 · 경로 변수 전체를 맵으로 받는다. 변환도 필수 판정도 없다
                continue;
            }
            if (parameter.hasParameterAnnotation(PathVariable.class) || parameter.hasParameterAnnotation(RequestParam.class)) {
                convertedParameter |= convertsFromString(parameter);
            }
            RequestParam requestParam = parameter.getParameterAnnotation(RequestParam.class);
            if (requestParam != null) {
                // 빠지면 Spring이 400을 낸다 — required이고 defaultValue가 없고 Optional · @Nullable이 아닐 때
                convertedParameter |= requestParam.required()
                        && requestParam.defaultValue().equals(ValueConstants.DEFAULT_NONE)
                        && !parameter.isOptional();
            }
        }

        expect(problems, label, operation, "401", "UNAUTHORIZED",
                !isPublic || declared.contains(ErrorCode.UNAUTHORIZED));
        expect(problems, label, operation, "400", ErrorResponseCustomizer.FIELD_ERRORS_EXAMPLE, validatedBody);
        expect(problems, label, operation, "400", "BAD_REQUEST",
                requestBody || convertedParameter || declared.contains(ErrorCode.BAD_REQUEST));
        for (ErrorCode code : declared) {
            expect(problems, label, operation, String.valueOf(code.getStatus().getCode()), code.getCode(), true);
        }
    }

    /** {@code @RequestParam} · {@code @PathVariable}의 이름 없는 {@code Map} — Spring의 Map 전용 리졸버가 받는다 */
    static boolean bindsAllValues(MethodParameter parameter) {
        if (!Map.class.isAssignableFrom(parameter.getParameterType())) {
            return false;
        }
        RequestParam requestParam = parameter.getParameterAnnotation(RequestParam.class);
        PathVariable pathVariable = parameter.getParameterAnnotation(PathVariable.class);
        if (requestParam != null) {
            return !StringUtils.hasText(requestParam.name()) && !StringUtils.hasText(requestParam.value());
        }
        return pathVariable != null && !StringUtils.hasText(pathVariable.name()) && !StringUtils.hasText(pathVariable.value());
    }

    /**
     * 문자열에서 값을 바꿔야 하는가. 컬렉션 · 배열은 원소 타입, {@code Optional}은 안쪽 타입을 본다.
     * 핸들러 클래스 기준으로 푼다 — 상위 컨트롤러의 {@code T}를 하위 클래스가 정한 경우. 와일드카드는 상한으로 풀린다.
     * {@code String}이 대입되는 타입은 문자열을 그대로 받고, {@code Map}은 문자열 → Map 변환기가 없어 400이 아니라 500이다
     * (문자열 생성자가 있는 {@code Map} 하위 타입은 실제로 400이지만 보지 않는다 — 한계)
     */
    static boolean convertsFromString(MethodParameter parameter) {
        ResolvableType resolvable = ResolvableType.forMethodParameter(parameter.nestedIfOptional());
        Class<?> type = resolvable.resolve(Object.class);
        if (type.isArray()) {
            type = type.getComponentType();
        } else if (Collection.class.isAssignableFrom(type)) {
            type = resolvable.asCollection().resolveGeneric(0);
            if (type == null) {
                return false;
            }
        }
        // String이 대입되는 타입(CharSequence · Object · 상한이 그런 타입 변수 등)은 문자열을 그대로 받는다
        return !type.isAssignableFrom(String.class) && type != MultipartFile.class && type != Part.class
                && !Map.class.isAssignableFrom(type);
    }

    /** OpenAPI 3.1은 {@code type}이 문자열 또는 배열이다 — 어느 쪽이든 {@code object} 하나여야 한다 */
    private static boolean isObjectType(JsonNode schema) {
        JsonNode type = schema.path("type");
        if (type.isArray()) {
            return type.size() == 1 && "object".equals(type.get(0).asString());
        }
        return "object".equals(type.asString());
    }

    private static void expect(List<String> problems, String label, JsonNode operation, String status,
                               String exampleName, boolean expected) {
        boolean present = operation.path("responses").path(status).path("content").path("application/json")
                .path("examples").has(exampleName);
        if (present != expected) {
            problems.add(label + ": " + status + " " + exampleName + (expected ? " 없음" : " 있으면 안 된다"));
        }
    }

    private static void forEachOperation(JsonNode root, java.util.function.BiConsumer<String, JsonNode> action) {
        for (Map.Entry<String, JsonNode> path : root.path("paths").properties()) {
            for (Map.Entry<String, JsonNode> operation : path.getValue().properties()) {
                if (HTTP_METHODS.contains(operation.getKey())) {
                    action.accept(operation.getKey().toUpperCase() + " " + path.getKey(), operation.getValue());
                }
            }
        }
    }

    /** 오퍼레이션의 응답 상태 코드 목록. */
    public static List<String> responseCodes(String rawJson, String method, String path) {
        List<String> codes = new ArrayList<>();
        operation(rawJson, method, path).path("responses").propertyNames().forEach(codes::add);
        return codes;
    }

    /** multipart 요청 본문 스키마의 필수 필드 목록. */
    public static List<String> multipartRequiredFields(String rawJson, String method, String path) {
        List<String> fields = new ArrayList<>();
        operation(rawJson, method, path).path("requestBody").path("content").path("multipart/form-data")
                .path("schema").path("required").forEach(field -> fields.add(field.asString()));
        return fields;
    }

    private static JsonNode operation(String rawJson, String method, String path) {
        JsonNode operation = MAPPER.readTree(rawJson).path("paths").path(path).path(method.toLowerCase());
        if (operation.isMissingNode()) {
            throw new AssertionError("명세에 오퍼레이션이 없다: " + method + " " + path);
        }
        return operation;
    }

    /** {@code servers}는 게이트웨이 origin 상대 경로 {@code /} 하나여야 한다. 스냅샷에서 지우므로 여기서 본다. */
    static void assertServersIsGatewayOrigin(JsonNode raw) {
        JsonNode servers = raw.path("servers");
        if (!servers.isArray() || servers.size() != 1 || !"/".equals(servers.get(0).path("url").asString())) {
            throw new AssertionError("servers는 [{url: \"/\"}] 하나여야 한다(게이트웨이 origin): " + servers);
        }
    }

    /** OpenAPI 3.1 파서로 읽어 문서가 만들어지고 진단 메시지가 없는지 본다. */
    static void assertValidOpenApi(String label, String json) {
        SwaggerParseResult result = new OpenAPIV3Parser().readContents(json, null, new ParseOptions());
        List<String> messages = result.getMessages() == null ? List.of() : result.getMessages();
        if (result.getOpenAPI() == null || !messages.isEmpty()) {
            throw new AssertionError("OpenAPI " + label + "이 유효하지 않다: " + messages);
        }
    }

    /** 정규화한 명세를 2칸 들여쓰기 JSON으로 돌려준다(끝 줄바꿈 1개, LF). */
    public static String normalize(JsonNode raw) {
        JsonNode normalized = normalizeNode(raw, List.of());
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(normalized)
                .replace("\r\n", "\n") + "\n";
    }

    /**
     * 정렬 여부는 배열 이름이 아니라 <b>OpenAPI 문서 안의 위치</b>로 정한다(#201 리뷰).
     * 예시 데이터({@code example} · {@code examples} · {@code default} · {@code const} · {@code enum}) 아래는 값이라 손대지 않는다.
     *
     * @param path 루트에서 이 노드까지의 키 목록
     */
    private static JsonNode normalizeNode(JsonNode node, List<String> path) {
        if (node.isObject()) {
            Map<String, JsonNode> sorted = new TreeMap<>();
            for (Map.Entry<String, JsonNode> entry : node.properties()) {
                if (path.isEmpty() && entry.getKey().equals("servers")) {
                    continue;
                }
                sorted.put(entry.getKey(), normalizeNode(entry.getValue(), append(path, entry.getKey())));
            }
            ObjectNode result = MAPPER.createObjectNode();
            sorted.forEach(result::set);
            return result;
        }
        if (node.isArray()) {
            List<JsonNode> items = new ArrayList<>();
            node.forEach(item -> items.add(normalizeNode(item, append(path, "[]"))));
            if (isParameterList(path)) {
                items.sort(Comparator.comparing(OpenApiContract::parameterSortKey));
            } else if ((isOperationTags(path) || isSchemaRequired(path)) && allText(items)) {
                items.sort(Comparator.comparing(JsonNode::asString));
            }
            ArrayNode result = MAPPER.createArrayNode();
            items.forEach(result::add);
            return result;
        }
        return node;
    }

    private static final Set<String> ERROR_SCHEMA_REQUIRED = Set.of("success", "errorCode", "message");
    private static final Set<String> HTTP_METHODS =
            Set.of("get", "put", "post", "delete", "options", "head", "patch", "trace");
    private static final Set<String> DATA_KEYS =
            Set.of("example", "examples", "default", "const", "enum");

    /** {@code paths.{경로}.parameters} 또는 {@code paths.{경로}.{메서드}.parameters} */
    private static boolean isParameterList(List<String> path) {
        int n = path.size();
        if (n == 3 && path.get(0).equals("paths") && path.get(2).equals("parameters")) {
            return true;
        }
        return n == 4 && path.get(0).equals("paths") && HTTP_METHODS.contains(path.get(2))
                && path.get(3).equals("parameters");
    }

    /** {@code paths.{경로}.{메서드}.tags} — 최상위 {@code tags}(UI 섹션 순서)는 대상이 아니다 */
    private static boolean isOperationTags(List<String> path) {
        int n = path.size();
        return n == 4 && path.get(0).equals("paths") && HTTP_METHODS.contains(path.get(2))
                && path.get(3).equals("tags");
    }

    /** 스키마의 {@code required}(이름 목록). 예시 데이터 아래의 같은 이름 배열은 제외한다 */
    private static boolean isSchemaRequired(List<String> path) {
        if (path.isEmpty() || !path.get(path.size() - 1).equals("required")) {
            return false;
        }
        return path.stream().noneMatch(DATA_KEYS::contains)
                && (path.contains("schema") || path.contains("schemas") || path.contains("properties"));
    }

    private static List<String> append(List<String> path, String key) {
        List<String> next = new ArrayList<>(path);
        next.add(key);
        return List.copyOf(next);
    }

    private static String parameterSortKey(JsonNode parameter) {
        if (parameter.has("$ref")) {
            return "1|" + parameter.get("$ref").asString();
        }
        return "0|" + parameter.path("in").asString() + "|" + parameter.path("name").asString();
    }

    private static boolean allText(List<JsonNode> items) {
        return items.stream().allMatch(JsonNode::isString);
    }

    private static Path snapshotDir() {
        String dir = System.getProperty(SNAPSHOT_DIR_PROPERTY);
        if (dir == null || dir.isBlank()) {
            throw new IllegalStateException(SNAPSHOT_DIR_PROPERTY + " 시스템 속성이 없다. Gradle test 태스크로 실행한다(루트 build.gradle).");
        }
        return Path.of(dir);
    }

    private static Path write(Path path, String content) {
        try {
            Files.createDirectories(path.toAbsolutePath().getParent());
            return Files.writeString(path, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
