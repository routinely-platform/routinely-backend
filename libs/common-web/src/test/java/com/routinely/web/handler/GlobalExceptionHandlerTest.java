package com.routinely.web.handler;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.AppenderBase;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("GlobalExceptionHandler")
@WebMvcTest(controllers = GlobalExceptionHandlerTest.TestController.class)
@Import({GlobalExceptionHandler.class, GlobalExceptionHandlerTest.TestController.class})
class GlobalExceptionHandlerTest {

    @SpringBootConfiguration
    static class TestConfig {
    }

    @Autowired
    MockMvc mockMvc;

    // 콘솔 문자열 대신 로그 이벤트를 본다 — 로그 패턴 · 다른 스레드 출력과 무관하게 레벨 · 개수 · Throwable을 단언한다.
    // 루트에 붙여 Spring 자신의 경고도 함께 잡는다. MockMvc는 테스트 스레드에서 처리하므로 그 스레드가 기록한 것만 담는다
    private TestThreadAppender appender;
    private final Logger rootLogger = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

    @BeforeEach
    void attachAppender() {
        // @BeforeEach는 테스트 메서드와 같은 스레드에서 돈다 — 그 스레드를 테스트 스레드로 잡는다
        appender = new TestThreadAppender(Thread.currentThread());
        appender.start();
        rootLogger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        rootLogger.detachAppender(appender);
        appender.stop();
    }

    @Test
    @DisplayName("BusinessException_ErrorCode상태값으로응답")
    void businessException_respondsWithErrorCodeStatus() throws Exception {
        mockMvc.perform(get("/test/business"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorCode").value("USER_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value(ErrorCode.USER_NOT_FOUND.getMessage()));
    }

    @Test
    @DisplayName("BusinessException_커스텀메시지_응답에반영")
    void businessException_customMessage_reflectedInResponse() throws Exception {
        mockMvc.perform(get("/test/business-custom"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("USER_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("user:42 를 찾을 수 없습니다."));
    }

    @Test
    @DisplayName("MethodArgumentNotValidException_400과필드에러맵응답")
    void validation_respondsWithBadRequestAndFieldMap() throws Exception {
        String body = "{\"name\":\"\"}";

        mockMvc.perform(post("/test/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.data.name").value("이름은 필수입니다."));
    }

    @Test
    @DisplayName("MaxUploadSizeExceededException_413이아니라기존계약대로400_FILE_SIZE_EXCEEDED")
    void maxUploadSize_keepsFileSizeExceededContract() throws Exception {
        mockMvc.perform(get("/test/upload-too-large"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("FILE_SIZE_EXCEEDED"))
                .andExpect(jsonPath("$.message").value(ErrorCode.FILE_SIZE_EXCEEDED.getMessage()));
    }

    @Nested
    @DisplayName("프레임워크 4xx (#217)")
    class FrameworkClientErrors {

        static Stream<Arguments> clientErrors() {
            return Stream.of(
                    Arguments.of("없는 경로", get("/test/does-not-exist"), 404, ErrorCode.NOT_FOUND),
                    Arguments.of("지원하지 않는 메서드", put("/test/validate")
                            .contentType(MediaType.APPLICATION_JSON).content("{}"), 405, ErrorCode.METHOD_NOT_ALLOWED),
                    Arguments.of("지원하지 않는 Content-Type", post("/test/validate")
                            .contentType(MediaType.TEXT_PLAIN).content("x"), 415, ErrorCode.UNSUPPORTED_MEDIA_TYPE),
                    Arguments.of("깨진 JSON", post("/test/validate")
                            .contentType(MediaType.APPLICATION_JSON).content("{bad"), 400, ErrorCode.BAD_REQUEST),
                    Arguments.of("필수 헤더 누락", get("/test/header"), 400, ErrorCode.BAD_REQUEST),
                    Arguments.of("필수 쿼리 파라미터 누락", get("/test/param"), 400, ErrorCode.BAD_REQUEST),
                    Arguments.of("multipart 필수 파트 누락", multipart("/test/part")
                            .file(new MockMultipartFile("memo", "hi".getBytes())), 400, ErrorCode.BAD_REQUEST),
                    Arguments.of("경로 변수 타입 오류", get("/test/items/abc"), 400, ErrorCode.BAD_REQUEST),
                    Arguments.of("JSON을 받지 않는 Accept", get("/test/json")
                            .accept(MediaType.IMAGE_PNG), 406, ErrorCode.NOT_ACCEPTABLE)
            );
        }

        @ParameterizedTest(name = "{0} → {2} {3}")
        @MethodSource("clientErrors")
        @DisplayName("프레임워크4xx_원래상태와공통코드로응답하고_ERROR로그가없다")
        void frameworkClientError_respondsWithStatusAndCommonCode_withoutErrorLog(
                String situation, RequestBuilder request, int expectedStatus, ErrorCode expectedCode) throws Exception {
            mockMvc.perform(request)
                    .andExpect(status().is(expectedStatus))
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.errorCode").value(expectedCode.getCode()))
                    .andExpect(jsonPath("$.message").value(expectedCode.getMessage()));

            assertThat(expectedCode.getStatus().getCode()).isEqualTo(expectedStatus);
            assertSingleClientWarn(expectedStatus);
        }

        @Test
        @DisplayName("405_Allow헤더를_그대로전달한다")
        void methodNotAllowed_keepsAllowHeader() throws Exception {
            mockMvc.perform(put("/test/validate").contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isMethodNotAllowed())
                    .andExpect(header().string("Allow", containsString("POST")));
        }

        @Test
        @DisplayName("415_Accept헤더를_그대로전달한다")
        void unsupportedMediaType_keepsAcceptHeader() throws Exception {
            mockMvc.perform(post("/test/validate").contentType(MediaType.TEXT_PLAIN).content("x"))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(header().string("Accept", containsString(MediaType.APPLICATION_JSON_VALUE)));
        }

        @Test
        @DisplayName("JSON을받지않는Accept여도_없는경로는404_JSON본문")
        void notFound_withImageAccept_stillJsonBody() throws Exception {
            mockMvc.perform(get("/test/does-not-exist").accept(MediaType.IMAGE_PNG))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
        }

        @Test
        @DisplayName("JSON을받지않는Accept여도_BusinessException은JSON본문")
        void businessException_withImageAccept_stillJsonBody() throws Exception {
            mockMvc.perform(get("/test/business").accept(MediaType.IMAGE_PNG))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.errorCode").value("USER_NOT_FOUND"));
        }
    }

    @Nested
    @DisplayName("4xx 로그 내용 (#217)")
    class ClientErrorLog {

        @Test
        @DisplayName("쿼리·경로·헤더·본문의값이_로그에남지않는다")
        void clientErrorLog_doesNotContainRequestValues() throws Exception {
            mockMvc.perform(get("/test/items/PATHMARKER").queryParam("token", "QUERYMARKER"))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(get("/test/header").header("X-User-Id", "HEADERMARKER"))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(post("/test/validate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"password\":BODYMARKER}"))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(get("/test/unknown/NOTFOUNDMARKER"))
                    .andExpect(status().isNotFound());

            assertThat(handlerEvents()).hasSize(4)
                    .allSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
            assertThat(testThreadEvents())
                    .allSatisfy(event -> assertThat(renderedWithCauses(event))
                            .doesNotContain("PATHMARKER", "QUERYMARKER", "HEADERMARKER", "BODYMARKER", "NOTFOUNDMARKER"));
        }

        @Test
        @DisplayName("매칭된경로패턴과_누락·변환실패한이름은_남긴다")
        void clientErrorLog_containsPatternAndNames() throws Exception {
            mockMvc.perform(get("/test/items/abc")).andExpect(status().isBadRequest());
            mockMvc.perform(get("/test/header")).andExpect(status().isBadRequest());

            assertThat(handlerMessages())
                    .containsExactly(
                            "Client error: method=GET, pattern=/test/items/{id}, status=400, "
                                    + "exception=MethodArgumentTypeMismatchException, parameter=id",
                            "Client error: method=GET, pattern=/test/header, status=400, "
                                    + "exception=MissingRequestHeaderException, missingHeader=X-User-Id");
        }

        @Test
        @DisplayName("매칭된컨트롤러가없는404는_경로를남기지않는다")
        void notFoundLog_hasNoPath() throws Exception {
            mockMvc.perform(get("/test/does-not-exist")).andExpect(status().isNotFound());

            assertThat(handlerMessages())
                    .containsExactly("Client error: method=GET, pattern=-, status=404, exception=NoResourceFoundException");
        }
    }

    @Nested
    @DisplayName("서버 오류는 그대로 500 계열 + ERROR")
    class ServerErrors {

        @Test
        @DisplayName("일반Exception_500InternalServerError응답과_ERROR로그")
        void unexpectedException_respondsWith500() throws Exception {
            mockMvc.perform(get("/test/boom"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.errorCode").value("INTERNAL_SERVER_ERROR"))
                    .andExpect(content().string(containsString("서버 오류")));

            assertSingleServerError("Unexpected error", IllegalStateException.class);
        }

        @Test
        @DisplayName("변환기없음(ConversionNotSupported)은_400이아니라500과_ERROR로그")
        void conversionNotSupported_staysServerError() throws Exception {
            mockMvc.perform(get("/test/conversion").queryParam("value", "x"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.errorCode").value("INTERNAL_SERVER_ERROR"));

            assertSingleServerError("Unexpected error",
                    org.springframework.web.method.annotation.MethodArgumentConversionNotSupportedException.class);
        }

        @Test
        @DisplayName("5xx_ErrorResponse(503)는_상태를유지하고_SERVICE_UNAVAILABLE과_ERROR로그")
        void serverErrorResponse_keepsStatus_withErrorLog() throws Exception {
            mockMvc.perform(get("/test/timeout"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"))
                    .andExpect(jsonPath("$.message").value(ErrorCode.SERVICE_UNAVAILABLE.getMessage()));

            assertSingleServerError("Server error: status=503, exception=AsyncRequestTimeoutException",
                    AsyncRequestTimeoutException.class);
        }

        @Test
        @DisplayName("5xx_BusinessException은_상태와본문을유지하고_ERROR로그에원인스택이붙는다")
        void serverBusinessException_keepsResponse_withErrorLogAndCause() throws Exception {
            mockMvc.perform(get("/test/business-server"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.errorCode").value("FILE_UPLOAD_FAILED"))
                    .andExpect(jsonPath("$.message").value(ErrorCode.FILE_UPLOAD_FAILED.getMessage()));

            assertSingleServerError("Server business exception: status=500, code=FILE_UPLOAD_FAILED",
                    BusinessException.class);
            ILoggingEvent event = handlerEvents().getFirst();
            assertThat(event.getFormattedMessage()).isEqualTo(
                    "Server business exception: status=500, code=FILE_UPLOAD_FAILED, message="
                            + ErrorCode.FILE_UPLOAD_FAILED.getMessage());
            assertThat(event.getThrowableProxy().getCause()).isNotNull();
            assertThat(event.getThrowableProxy().getCause().getClassName())
                    .isEqualTo(IllegalStateException.class.getName());
            assertThat(renderedWithCauses(event)).contains("storage down");
        }

        @Test
        @DisplayName("5xx_BusinessException의_커스텀문구(503안내)는_응답에그대로나간다")
        void serverBusinessException_customMessage_keptInResponse() throws Exception {
            mockMvc.perform(get("/test/business-unavailable"))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.errorCode").value("SERVICE_UNAVAILABLE"))
                    .andExpect(jsonPath("$.message").value("잠시 후 다시 시도해 주세요. 3일 안에 다시 인증할 수 있습니다."));

            assertSingleServerError("Server business exception: status=503, code=SERVICE_UNAVAILABLE",
                    BusinessException.class);
            assertThat(handlerEvents().getFirst().getFormattedMessage()).isEqualTo(
                    "Server business exception: status=503, code=SERVICE_UNAVAILABLE, "
                            + "message=잠시 후 다시 시도해 주세요. 3일 안에 다시 인증할 수 있습니다.");
        }
    }

    @Test
    @DisplayName("4xx_BusinessException은_WARN한줄만남기고_스택이없다")
    void clientBusinessException_logsSingleWarnWithoutStack() throws Exception {
        mockMvc.perform(get("/test/business"))
                .andExpect(status().isNotFound());

        assertThat(handlerEvents()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).isEqualTo(
                    "Business exception: code=USER_NOT_FOUND, message=" + ErrorCode.USER_NOT_FOUND.getMessage());
            assertThat(event.getThrowableProxy()).isNull();
        });
        assertThat(testThreadEvents())
                .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.ERROR));
    }

    // 테스트 스레드에서 난 로그 이벤트만 — 다른 스레드의 출력과 섞지 않는다
    private List<ILoggingEvent> testThreadEvents() {
        return List.copyOf(appender.events);
    }

    private List<ILoggingEvent> handlerEvents() {
        return testThreadEvents().stream()
                .filter(event -> GlobalExceptionHandler.class.getName().equals(event.getLoggerName()))
                .toList();
    }

    private List<String> handlerMessages() {
        return handlerEvents().stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    // 4xx: 처리기의 WARN이 정확히 한 줄 · 스택 없음 · 테스트 스레드에 WARN을 넘는 로그나 Throwable이 붙은 로그가 없다
    private void assertSingleClientWarn(int expectedStatus) {
        assertThat(handlerEvents()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage()).startsWith("Client error:").contains("status=" + expectedStatus);
            assertThat(event.getThrowableProxy()).isNull();
        });
        assertThat(testThreadEvents())
                .noneMatch(event -> event.getLevel().isGreaterOrEqual(Level.ERROR))
                .noneMatch(event -> event.getThrowableProxy() != null);
    }

    // 5xx · 예상 못 한 예외: 처리기의 ERROR가 정확히 한 줄이고 원인 예외(스택)가 붙어 있다
    private void assertSingleServerError(String messagePrefix, Class<? extends Throwable> expectedThrowable) {
        assertThat(handlerEvents()).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.ERROR);
            assertThat(event.getFormattedMessage()).startsWith(messagePrefix);
            assertThat(event.getThrowableProxy()).isNotNull();
            assertThat(event.getThrowableProxy().getClassName()).isEqualTo(expectedThrowable.getName());
        });
    }

    // 포맷된 메시지와 원인 체인의 메시지를 모두 이어 붙인다 — 스택으로 새는 값까지 본다
    private static String renderedWithCauses(ILoggingEvent event) {
        List<String> parts = new ArrayList<>();
        parts.add(event.getFormattedMessage());
        for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
            parts.add(proxy.getClassName() + ": " + proxy.getMessage());
        }
        return String.join("\n", parts);
    }

    /*
     * 기록하는 순간의 스레드로 거른다. Logback의 getThreadName()은 이벤트를 처음 읽을 때 이름을 정하므로,
     * 저장해 두었다가 나중에 읽으면 다른 스레드의 이벤트도 테스트 스레드 이름으로 읽힐 수 있다.
     * append()는 로그를 남긴 스레드에서 불리므로 Thread 객체를 그 자리에서 비교한다. 리스트는 다른 스레드가 동시에 쓸 수 있어 스레드 안전하게 둔다
     */
    static final class TestThreadAppender extends AppenderBase<ILoggingEvent> {

        private final Thread testThread;
        final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();

        TestThreadAppender(Thread testThread) {
            this.testThread = testThread;
        }

        @Override
        protected void append(ILoggingEvent event) {
            if (Thread.currentThread() == testThread) {
                event.prepareForDeferredProcessing();
                events.add(event);
            }
        }
    }

    @RestController
    @RequestMapping("/test")
    static class TestController {

        @GetMapping("/business")
        void business() {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }

        @GetMapping("/business-custom")
        void businessCustom() {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND, "user:42 를 찾을 수 없습니다.");
        }

        @GetMapping("/business-server")
        void businessServer() {
            throw new BusinessException(ErrorCode.FILE_UPLOAD_FAILED, ErrorCode.FILE_UPLOAD_FAILED.getMessage(),
                    new IllegalStateException("storage down"));
        }

        @GetMapping("/business-unavailable")
        void businessUnavailable() {
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE,
                    "잠시 후 다시 시도해 주세요. 3일 안에 다시 인증할 수 있습니다.", new IllegalStateException("grpc down"));
        }

        @PostMapping("/validate")
        void validate(@Valid @RequestBody TestRequest request) {
        }

        @GetMapping("/boom")
        void boom() {
            throw new IllegalStateException("예상치 못한 오류");
        }

        @GetMapping("/header")
        void header(@RequestHeader("X-User-Id") Long userId) {
        }

        @GetMapping("/param")
        void param(@RequestParam("page") Integer page) {
        }

        @GetMapping("/items/{id}")
        void item(@PathVariable("id") Long id) {
        }

        @PostMapping(value = "/part", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        void part(@RequestPart("image") MultipartFile image) {
        }

        @GetMapping("/json")
        Map<String, Boolean> json() {
            return Map.of("ok", true);
        }

        // String → NoConverterType 변환기가 없다 — 클라이언트가 무엇을 보내도 실패하는 서버 설정 문제
        @GetMapping("/conversion")
        void conversion(@RequestParam("value") NoConverterType value) {
        }

        @GetMapping("/timeout")
        void timeout() {
            throw new AsyncRequestTimeoutException();
        }

        @GetMapping("/upload-too-large")
        void uploadTooLarge() {
            throw new MaxUploadSizeExceededException(1);
        }
    }

    static final class NoConverterType {
        private NoConverterType(int unused) {
        }
    }

    @Getter
    @NoArgsConstructor
    static class TestRequest {
        @NotBlank(message = "이름은 필수입니다.")
        private String name;
    }
}
