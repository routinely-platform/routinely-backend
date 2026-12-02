# 예외 처리 구현 패턴

## 모듈별 위치

| 클래스 | 모듈 | 패키지 |
|---|---|---|
| `ErrorStatus` (enum) | common-core | `com.routinely.core.exception` |
| `ErrorCode` (enum) | common-core | `com.routinely.core.exception` |
| `BusinessException` | common-core | `com.routinely.core.exception` |
| `GlobalExceptionHandler` | common-web | `com.routinely.web.handler` |

---

## ErrorStatus (enum)

`spring-web` 의존 없이 HTTP 상태코드를 표현하기 위한 enum. `common-core`에 위치한다.

```java
@Getter
public enum ErrorStatus {
    BAD_REQUEST(400),
    UNAUTHORIZED(401),
    FORBIDDEN(403),
    NOT_FOUND(404),
    METHOD_NOT_ALLOWED(405),
    NOT_ACCEPTABLE(406),
    CONFLICT(409),
    UNSUPPORTED_MEDIA_TYPE(415),
    TOO_MANY_REQUESTS(429),
    INTERNAL_SERVER_ERROR(500),
    SERVICE_UNAVAILABLE(503);

    private final int code;
}
```

## ErrorCode (enum)

각 에러 코드는 `code`, `message`, `status` 필드를 가진다.

```java
@Getter
public enum ErrorCode {
    VALIDATION_FAILED("VALIDATION_FAILED", "유효성 검사에 실패했습니다.", ErrorStatus.BAD_REQUEST),
    BAD_REQUEST("BAD_REQUEST", "잘못된 요청입니다.", ErrorStatus.BAD_REQUEST),
    NOT_FOUND("NOT_FOUND", "요청한 경로를 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),
    // ... METHOD_NOT_ALLOWED · NOT_ACCEPTABLE · UNSUPPORTED_MEDIA_TYPE (아래 "프레임워크 예외")
    CHALLENGE_NOT_FOUND("CHALLENGE_NOT_FOUND", "챌린지를 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),
    CHALLENGE_ALREADY_JOINED("CHALLENGE_ALREADY_JOINED", "이미 참여한 챌린지입니다.", ErrorStatus.CONFLICT),
    // ... 서비스별 추가;

    private final String code;
    private final String message;
    private final ErrorStatus status;

    ErrorCode(String code, String message, ErrorStatus status) { ... }
}
```

전체 에러 코드 목록 → `common-core/.../exception/ErrorCode.java`

---

## BusinessException

도메인 예외는 단일 클래스로 통일. 도메인별 예외 클래스 다수 생성 금지.

```java
@Getter
public class BusinessException extends RuntimeException {
    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode) { ... }
    public BusinessException(ErrorCode errorCode, String customMessage) { ... }
}
```

---

## GlobalExceptionHandler (common-web)

서블릿 서비스 5개(user · routine · challenge · chat · notification)에 `WebAutoConfiguration`으로 등록된다.
서비스마다 `UnknownPathResponseTest`가 등록 누락을 잡는다(없는 경로 → 404 `NOT_FOUND`).

### 처리 순서

`@ExceptionHandler`는 **예외 타입이 가까운 쪽**이 이긴다. 그래서 전용 핸들러가 먼저고, 나머지는 `Exception` 핸들러에 모인다.

| 예외 | 상태 | errorCode | 로그 |
|---|:-:|---|---|
| `MethodArgumentNotValidException` (`@Valid` 실패 — 본문 DTO · 쿼리 DTO) | 400 | `VALIDATION_FAILED` + `data` 필드 맵 | WARN |
| `MaxUploadSizeExceededException` | 400 (프레임워크 상태 413을 쓰지 않는다) | `FILE_SIZE_EXCEEDED` | WARN |
| `BusinessException` 중 **4xx** | `ErrorCode`의 상태 | `ErrorCode` | WARN 한 줄 |
| `BusinessException` 중 **5xx** (`FILE_UPLOAD_FAILED` · `SERVICE_UNAVAILABLE` 등) | `ErrorCode`의 상태 | `ErrorCode` | ERROR + 스택(원인 예외 포함) (#224) |
| `HttpMessageNotReadableException` (깨진 JSON) | 400 | `BAD_REQUEST` | WARN 한 줄 |
| `MethodArgumentTypeMismatchException` (`/routines/abc`) | 400 | `BAD_REQUEST` | WARN 한 줄 |
| `Exception` 중 **`ErrorResponse` 4xx** | 예외가 가진 상태 | 아래 표 | WARN 한 줄 |
| `Exception` 중 **`ErrorResponse` 5xx** | 예외가 가진 상태 | 503 → `SERVICE_UNAVAILABLE`, 그 밖 → `INTERNAL_SERVER_ERROR` | ERROR + 스택 |
| 그 밖의 `Exception` | 500 | `INTERNAL_SERVER_ERROR` | ERROR + 스택 |

### 프레임워크 예외 (#217)

Spring MVC 예외 대부분은 `ErrorResponse`를 구현해 자기 상태 코드와 헤더를 갖고 있다. `Exception` 핸들러는 이를 먼저 확인해
**상태와 헤더(405 `Allow` · 415 `Accept`)는 그대로 두고 본문만 `ApiResponse.fail`로 바꾼다.**

| 상태 | errorCode | 대표 예외 |
|:-:|---|---|
| 400 | `BAD_REQUEST` | `MissingRequestHeaderException`(`X-User-Id` 누락) · `MissingServletRequestParameterException` · `MissingServletRequestPartException` · `HandlerMethodValidationException` |
| 404 | `NOT_FOUND` | `NoResourceFoundException`(없는 경로) · `NoHandlerFoundException` |
| 405 | `METHOD_NOT_ALLOWED` | `HttpRequestMethodNotSupportedException` |
| 406 | `NOT_ACCEPTABLE` | `HttpMediaTypeNotAcceptableException` |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | `HttpMediaTypeNotSupportedException` |
| 그 밖 4xx | `BAD_REQUEST` (폴백 — HTTP 상태는 예외의 값) | — |

- `ErrorResponse`가 아닌 표준 예외는 두 개라 전용 핸들러로 둔다(`HttpMessageNotReadableException` · `MethodArgumentTypeMismatchException`).
- **`TypeMismatchException`으로 넓히지 않는다.** 형제인 `ConversionNotSupportedException`(변환기 없음)은 서버 설정 문제라 500 · ERROR로 남아야 한다.
- 깨진 multipart(`MultipartException`, boundary 누락 등)는 서버 I/O 실패와 구분되지 않아 500으로 둔다.

### 응답 형식

- 본문은 `ApiResponse.fail`이다. **프레임워크 오류의 `message`는 `ErrorCode`의 고정 문구**이고, 프레임워크 예외 문구(영어 · 내부 정보)를 내보내지 않는다 — 프론트가 `message`를 화면에 띄운다.
  `BusinessException`은 던질 때 지정한 문구를 그대로 낸다(5xx도 같다 — 예: 수행 인증 503의 재인증 안내 문구).
  그래서 **문구에 내부 값을 싣지 않는다.** 파일 저장소 실패(`S3FileStorage`)는 오브젝트 키를 빼고 `ErrorCode` 고정 문구를 쓴다. 진단은 원인 예외로 한다(#224).
- **`Accept`와 상관없이 JSON**이다. Content-Type을 지정해 응답 협상을 건너뛴다(`Accept: image/png` 요청에도 본문이 빠지지 않는다).
  서비스 전용 처리기(예: user-service `UserServiceExceptionHandler`)도 같은 규칙을 따른다. `HEAD` 요청은 본문이 없다.
- `data` 필드 맵은 `@Valid` 실패에만 온다. `BusinessException`으로 던진 `VALIDATION_FAILED`에는 없다.
  쿼리 파라미터도 쿼리 DTO(`@Valid @ModelAttribute`)로 검사하므로 오류가 `data.{파라미터명}`에 온다(#225). 여러 값에 걸친 조합 오류는 `data.{@AssertTrue 프로퍼티명}`이다
- **같은 필드의 오류가 둘이면 마지막 것만 남는다**(`LinkedHashMap.put`). 그래서 필드 하나에는 문구 하나를 내는 제약만 건다 — 쿼리 DTO의 `@IntParam` 등이 형식 · 범위 · 공백을 한 번에 본다

### 프레임워크 4xx 로그 — 요청 값을 남기지 않는다

```
WARN Client error: method=GET, pattern=/api/v1/routines/{routineId}, status=400, exception=MethodArgumentTypeMismatchException, parameter=routineId
```

- 남기는 것: 메서드 · 상태 · 예외 이름 · **매칭된 경로 패턴**(컨트롤러가 매칭됐을 때만, 아니면 `-`) · 누락되거나 변환에 실패한 헤더 · 파라미터 · 파트의 **이름**
- 남기지 않는 것: `e.getMessage()`(깨진 JSON의 본문 조각 · 거부된 헤더 값이 실린다) · 실제 경로(경로 변수 값) · 쿼리 문자열
- 같은 요청의 다른 기록은 MDC의 traceId로 찾는다
- 이 규칙은 공통 처리기가 받은 **프레임워크 4xx**에 해당한다. `BusinessException`은 던질 때 지정한 메시지를 WARN에 남긴다 — 메시지에 요청 값을 넣지 않는다

### 알려진 한계 — 500의 원인 스택

예상 못 한 예외(500)는 ERROR와 **스택 전체**를 남긴다. 원인 예외 메시지에 요청 값이 실릴 수 있다.
예: 파일명에 NUL 문자가 든 multipart는 500이 되고, 원인(`InvalidFileNameException`) 메시지에 요청 파일명이 남는다.
4xx WARN의 값 제거는 이 경로에 적용되지 않는다. 이번에는 원인 메시지의 진단 정보를 보존하기로 했고(#217),
예외 타입 · 스택 프레임은 두고 요청에서 온 값만 가리는 처리는 하지 않았다.

5xx `BusinessException`도 같은 규칙으로 ERROR + 스택을 남긴다(#224). 그래서 **HTTP 공통 처리기까지 오는 경로에서는
5xx를 던지는 쪽이 로그를 남기지 않고 원인을 예외에 실어 던진다.** 던지기 전에 `log.error`를 남기면 같은 실패가 ERROR 두 줄이 된다.
처리기를 거치지 않는 경로(Kafka 소비자 · Inbox · 스케줄러)는 이 규칙의 대상이 아니다 — 거기서 로그를 지우면 아무 기록도 남지 않는다.

- gRPC Fail Closed(`RoutineServiceGrpcClient` · `ChallengeServiceGrpcClient`의 `failClosed`)는 로그 없이
  `BusinessException(SERVICE_UNAVAILABLE, 기본 문구, 원인)`을 던진다. fallback이 받는 원인은 넷이다
  - gRPC 오류(`StatusRuntimeException` — `UNAVAILABLE` · deadline 3초 초과 `DEADLINE_EXCEEDED` 등)
  - 서킷 OPEN(`CallNotPermittedException`) — gRPC를 부르지 않고 바로 차단
  - TimeLimiter 5초 초과(`TimeoutException`) — deadline보다 늦게 끊는 backstop
  - 응답 해석 실패(`IllegalStateException`) — 챌린지 상태가 `UNSPECIFIED` 등 알 수 없는 값
- 수행 인증은 이 예외를 안내 문구 503으로 다시 감싼다(`RoutineExecutionCompletionService`). 원인 체인이 그대로 이어진다
- 예외: 원인 예외가 없고 진단 값을 문구에 실을 수 없을 때는 던지기 전에 남긴다. 예: `RoutineExecutionServiceImpl.ensureEndDate`는
  `routineId` · `challengeId`를 ERROR로 남기고 500을 던진다. 이 값을 문구에 넣으면 응답으로 나가기 때문이다. 이 경우만 ERROR가 두 줄이다

---

## 유효성 검사 실패 응답 포맷

```json
{
  "success": false,
  "message": "유효성 검사에 실패했습니다.",
  "errorCode": "VALIDATION_FAILED",
  "data": {
    "email": "이메일 형식이 올바르지 않습니다.",
    "password": "비밀번호는 8자 이상이어야 합니다."
  }
}
```

## 유효성 검사 흐름

```
클라이언트 요청
    └── Controller (@RequestBody @Valid · @Valid @ModelAttribute 쿼리 DTO — BindingResult 없음)
          └── MethodArgumentNotValidException 자동 발생
                └── GlobalExceptionHandler → 400 응답
```
