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
- 던지는 `ErrorCode`는 메서드에 `@ApiErrorCode`로 선언한다(#219) — 예: `@ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "방장이 아니다")`.
  보호 API 401 · 본문 400 · 경로 변수 400은 자동이다. 범위: `exception-handling.md` "OpenAPI 명세의 오류 응답"

---

## 쿼리 파라미터 — 받기와 해석 (#225)

쿼리 파라미터는 `@RequestParam`으로 받고 — 값 하나는 `String`, 반복 값(`categoryCode`)은 `List<String>` —
해석(형식 · 범위 · 조합 검사와 변환)은 매핑 메서드 본문 밖에 둔다.
매핑 메서드에는 "해석 호출 → 서비스 호출"만 남긴다.

| 경우 | 둘 곳 | 예 |
|---|---|---|
| 여러 값에 걸친 검사가 있다(배타 · 기간 · 둘 다 변환한 뒤 범위 확인 같은 순서 계약) | 컨트롤러 옆 package-private **파서** — 검증이 끝난 값을 돌려준다 | `ExecutionQueryParser`(date와 기간의 배타 · 366일 상한), `ChallengeQueryParser`(page와 size를 모두 변환한 뒤 범위 확인) |
| 값마다 독립적으로 변환한다 — 메서드가 여럿이어도 | 컨트롤러 private 메서드 | `RoutineController`의 `parseBoolean` · `parseLong` |

```java
@GetMapping("/api/v1/routine-executions")
public ResponseEntity<ApiResponse<List<ExecutionResponse>>> getMyExecutions(
        @RequestHeader(HeaderConstants.USER_ID) Long userId,
        @RequestParam(required = false) @Nullable String date, ...) {
    ExecutionQueryParser.Query query = ExecutionQueryParser.parse(date, startDate, endDate, routineId, status);
    ...
}
```

- **오류는 `BusinessException(VALIDATION_FAILED, 문구)` 하나** — 첫 오류만, 최상위 `message`에 온다(`data` 맵 없음).
  검사 순서가 곧 계약이다. 해석 코드를 옮길 때 순서를 바꾸지 않고 테스트로 고정한다(예: `page=-1&size=abc`는 size 숫자 오류가 먼저)
- 문자열로 받는 이유 — 타입 파라미터(`Integer` · `LocalDate` · enum · `Boolean`)는 Spring 변환 규칙을 따라 허용 입력이 넓어진다
  (`isActive=yes` → true, `page=0x10` → 16, `2026-11-30+09:00` 날짜 허용). 변환 실패는 `GlobalExceptionHandler.handleTypeMismatch`로
  가서 공통 `BAD_REQUEST`가 되므로, 지금의 파라미터별 문구를 유지하려면 별도 매핑이 필요하다
- 파서는 상태가 없는 `final` 클래스 + static 메서드. 서비스 간 공통 유틸로 올리지 않는다 — 공백 · 기본값 · 문구 정책이 API마다 다르다
- 쿼리 DTO(`@Valid @ModelAttribute`)는 쓰지 않는다. 기본 바인더가 헤더 · `!`/`_` 접두사 · 인덱스 형식까지 읽어 바인더 제한이 따로 필요하고,
  지금 입력을 유지하려면 String 필드 + 커스텀 제약이 필요해 코드가 커진다(PR #228에서 검토)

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
