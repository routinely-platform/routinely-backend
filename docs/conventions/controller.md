# Controller / Request DTO 구현 패턴

## Controller 패턴

```java
@RestController
@RequestMapping("/api/v1/challenges")
@RequiredArgsConstructor
public class ChallengeController {

    private final ChallengeService challengeService;

    // @Valid 검사 실패 시 MethodArgumentNotValidException 자동 발생 → GlobalExceptionHandler 처리
    // BindingResult 파라미터 선언 금지 — 없어야 Spring이 자동으로 예외를 던짐
    @PostMapping
    public ResponseEntity<ApiResponse<ChallengeDto.CreateResponse>> create(
            @RequestBody @Valid ChallengeDto.CreateRequest request,
            @RequestHeader("X-User-Id") Long userId) {

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("챌린지 생성에 성공했습니다.",
                        challengeService.create(request, userId)));
    }

    @GetMapping("/{challengeId}")
    public ResponseEntity<ApiResponse<ChallengeDto.DetailResponse>> get(
            @PathVariable Long challengeId,
            @RequestHeader("X-User-Id") Long userId) {

        return ResponseEntity.ok(
                ApiResponse.ok("챌린지 조회에 성공했습니다.",
                        challengeService.get(challengeId, userId)));
    }
}
```

**규칙 요약:**
- `userId`는 항상 `@RequestHeader("X-User-Id")`로 수신 — 서비스에서 JWT 파싱 금지
- `BindingResult` 파라미터 선언 금지 — 없어야 Spring이 자동으로 예외를 던짐
- 반환 타입: `ResponseEntity<ApiResponse<T>>`

---

## Request DTO 유효성 검사 예시

```java
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public static class CreateRequest {

    @NotBlank(message = "제목은 필수입니다.")
    @Size(max = 100, message = "제목은 100자 이하여야 합니다.")
    private String title;

    @NotBlank(message = "설명은 필수입니다.")
    @Size(max = 500, message = "설명은 500자 이하여야 합니다.")
    private String description;

    @NotNull(message = "시작일은 필수입니다.")
    @FutureOrPresent(message = "시작일은 오늘 이후여야 합니다.")
    private LocalDate startDate;

    @NotNull(message = "종료일은 필수입니다.")
    @Future(message = "종료일은 미래여야 합니다.")
    private LocalDate endDate;

    @NotNull(message = "최대 인원은 필수입니다.")
    @Min(value = 2, message = "최소 2명 이상이어야 합니다.")
    @Max(value = 100, message = "최대 100명까지 가능합니다.")
    private Integer maxMembers;

    @NotNull(message = "공개 여부는 필수입니다.")
    private Boolean isPublic;
}
```

**메시지 작성 규칙:**
- 한국어로 작성
- `"필드명 + 조건"` 형태로 명확하게
- `message` 속성 항상 직접 지정 — 기본 메시지(`must not be blank`) 사용 금지

```java
// 나쁜 예
@NotBlank
private String title;

// 좋은 예
@NotBlank(message = "제목은 필수입니다.")
private String title;
```

---

## 쿼리 파라미터 — 쿼리 DTO (#225)

쿼리 파라미터는 `@Valid @ModelAttribute` **쿼리 DTO**로 받는다. 컨트롤러에서 `@RequestParam String`을 받아 직접 파싱 · 검사하지 않는다.
오류 위치가 본문 DTO와 같아진다 — 단일 필드는 `data.{파라미터명}`, 조합은 `data.{@AssertTrue 프로퍼티명}`.

```java
@InitBinder("executionQuery")                       // 이름 = 아래 @ModelAttribute 이름. 반드시 지정한다
void bindExecutionQuery(WebDataBinder binder) {
    QueryBinders.restrict(binder, ExecutionQuery.FIELDS);
}

@GetMapping("/api/v1/routine-executions")
public ResponseEntity<ApiResponse<List<ExecutionResponse>>> getMyExecutions(
        @RequestHeader(HeaderConstants.USER_ID) Long userId,
        @Valid @ModelAttribute("executionQuery") @ParameterObject ExecutionQuery query) { ... }
```

```java
@Getter
@Setter
public class RankingQuery {

    public static final String[] FIELDS = {"limit"};          // 바인더가 읽을 정확한 이름

    @Schema(type = "string", defaultValue = "3")              // type을 빼면 명세 기본값이 숫자 3이 된다
    @IntParam(message = "limit는 숫자여야 합니다.", blankMessage = "limit는 필수입니다.",
            min = 1, minMessage = "limit은 1 이상이어야 합니다.",
            max = 200, maxMessage = "limit은 200 이하여야 합니다.")
    private String limit = "3";

    public void setLimit(String limit) {
        this.limit = QueryValues.normalize(limit, "3");        // 빈 값 → 기본값, 내용이 있으면 trim
    }

    public int limitValue() {                                  // 검증을 통과한 뒤에만 부른다
        return QueryValues.toInt(limit);
    }
}
```

**본문 DTO와 다른 점과 이유:**

| | 본문 DTO | 쿼리 DTO | 이유 |
|---|---|---|---|
| 생성 | `@NoArgsConstructor(PROTECTED)` · setter 없음 | public 기본 생성자 · `@Getter @Setter` 클래스 | 데이터 바인더는 setter로 값을 넣는다. record는 `categoryCode[]=A&categoryCode[]=B`를 `"A,B"` 한 원소로 묶어 쓰지 않는다 |
| 필드 타입 | 실제 타입(`LocalDate` · `Integer`) | **원문 `String`**(목록은 `List<String>`) | Spring 변환은 `yes` · `1`을 true로, `0x10`을 16으로 받는다. 원문을 받아 `libs/common-web` `com.routinely.web.query`의 검증 어노테이션으로 거부한다 |
| 바인더 | 기본 | `@InitBinder("이름")` + `QueryBinders.restrict` | 기본 바인더는 헤더 · `!page`(기본값 접두사) · `_page`(마커 접두사) · `categoryCode[0]`까지 읽고 `categoryCode[256]`은 500이다. 정확한 이름만 읽게 한다 |

**규칙:**
- 검증은 `@IntParam` · `@LongParam` · `@DateParam` · `@EnumParam` · `@BooleanParam`(common-web)으로 한다. 검증기 하나가 형식 · 변환(오버플로 · 없는 날짜) · 범위를 보고 **문구 하나**를 낸다 — 같은 필드에 제약을 둘 걸면 `GlobalExceptionHandler`가 마지막 문구만 남긴다
  - 문구는 완성된 문장으로 적는다. 조사가 필드마다 다르다("page는" · "limit은")
  - `@Pattern`을 쓰지 않는다 — OpenAPI `pattern`으로 노출되어 trim 전 원문보다 좁게 문서화된다. 커스텀 제약은 명세에 아무것도 노출하지 않는다
- 값 규칙(`QueryValues.normalize`) — null(파라미터 없음)은 값 없음. 빈 문자열은 기본값이 있으면 기본값(`@RequestParam(defaultValue)`와 같다). 내용이 있으면 trim
  - 공백뿐인 값은 기본값이 있는 필드에서는 400("page는 필수입니다."), 없는 필드에서는 값 없음
  - 예외: `@DateParam(blankInvalid = true)`인 필드(실행 기록 `date`)는 빈 값 · 공백뿐인 값도 형식 오류다 — 파라미터가 왔는지로 조합을 판단하기 때문이다
  - trim 결과가 공백뿐이면 원문을 둔다 — **trim이 "값 없음" 판정을 바꾸지 않는다.** `trim()`은 U+0020 이하만 지우고 `isBlank()`는 유니코드 공백을 보므로, NUL만 있는 값(`%00`)이나 NUL + 전각 공백(`%00%E3%80%80`)을 그대로 trim하면 잘못된 값이 "값 없음"으로 통과한다. 이 불변식은 `QueryParamConstraintsTest`가 고정한다
- 여러 값에 걸친 규칙은 `@AssertTrue` 메서드로 둔다. 키(프로퍼티명)가 응답에 나가므로 뜻이 드러나게 짓는다(`dateWithoutRange` · `rangeComplete`). 형식이 틀린 값은 비교에서 빼서 NPE와 같은 원인의 중복 오류를 막는다
- `@InitBinder`의 이름을 빠뜨리면 모든 바인딩(`@RequestParam` 변환 포함)에 걸린다. 엔드포인트마다 "헤더 · `!` 접두사 무시" 회귀 테스트를 둔다
- 테스트는 `@WebMvcTest`로 한다. 바인딩과 검증이 HTTP 계층에서 일어나 컨트롤러 메서드를 직접 부르면 검사되지 않는다
- 제외: 경로 변수(`@PathVariable`) · multipart 파트 · 그대로 넘기는 단일 문자열(`RoutineTemplateController`의 `categoryCode`)
