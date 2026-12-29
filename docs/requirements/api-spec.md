# API 명세

> 모든 요청은 `Spring Cloud Gateway`를 통해 라우팅된다.
> 인증이 필요한 API는 `Authorization: Bearer {accessToken}` 헤더 필수.

**구현된 API의 요청 · 응답 필드와 오류 응답은 OpenAPI 명세가 단일 출처다(#201 · #219).** 이 문서는 명세에 담기지 않는 것만 둔다 —
인증 사용법 · 오류 정책 · 엔드포인트별 규칙과 시나리오(검사 순서 · 문구) · 아직 구현되지 않은 API의 설계.

| 보는 곳 | 내용 |
|---|---|
| Swagger UI — `http://localhost:8080/swagger-ui.html` (**local에서만**) | 게이트웨이 한 곳에서 서비스 명세를 드롭다운(user · routine · challenge)으로 골라 실제로 호출한다 |
| 기준 스냅샷 — [`docs/api/openapi/`](../api/openapi/) | 정규화한 명세(`{서비스}.json`). PR에서 계약 변경이 diff로 보인다. `check`가 생성 결과와 비교한다 |

## 인증 사용법

### Swagger UI로 호출하기 (local)

1. 인프라와 서비스(gateway · user · routine · challenge · registry)를 `local` 프로파일로 띄우고 `http://localhost:8080/swagger-ui.html`을 연다
2. 처음 열리는 `user-service`(드롭다운 기본값)에서 `POST /api/v1/auth/signup` → `POST /api/v1/auth/login`을 호출한다
3. 응답의 `data.accessToken`을 **Authorize → bearerAuth**에 넣는다(`Bearer ` 접두사 없이 토큰만)
4. 드롭다운에서 `routine-service` · `challenge-service`로 바꿔도 토큰은 유지된다(`persist-authorization` — 브라우저 저장소에 남는다. 지우려면 Authorize → Logout)
5. 보호 API를 호출한다. 게이트웨이가 토큰을 검증해 `X-User-Id`를 넣는다 — Swagger에는 이 헤더 입력란이 없다
6. Access Token이 만료되면 `POST /api/v1/auth/refresh`를 호출한다. refresh token은 HttpOnly 쿠키(`SameSite=Strict`, `Path=/api/v1/auth`)라 같은 origin에서 브라우저가 알아서 보낸다

- 공개 경로(토큰 없이 통과): `POST /api/v1/auth/{signup,login,refresh,logout}`. 명세에서는 `security: []`로 표시된다
- 명세의 `servers`는 `/`(게이트웨이 origin)다. 경로에 이미 `/api/v1`이 있어 접두사를 붙이지 않는다

### 신뢰 헤더 — 클라이언트가 보내도 무시된다

| 헤더 | 누가 넣나 | 클라이언트가 보내면 |
|---|---|---|
| `X-User-Id` | 게이트웨이 — JWT의 `id` 클레임 | 게이트웨이가 지운다(공개 경로) · 토큰 값으로 덮어쓴다(인증 경로) — #154 · ADR-0019 |
| `X-Gateway-Secret` | 게이트웨이 | 게이트웨이가 지우고 자기 값을 넣는다. 서비스는 값이 틀리면 401 |

Swagger에서 두 헤더를 숨기는 것은 **보안 통제가 아니다**(입력 편의일 뿐). 보호는 게이트웨이의 정화 · 덮어쓰기가 한다.

### 서비스를 직접 호출하기 (local)

local에서도 서비스의 `GatewayAuthFilter`가 켜져 있다(#201). 게이트웨이를 거치지 않으면 두 헤더를 직접 넣는다.

```bash
curl localhost:8082/api/v1/routines -H 'X-Gateway-Secret: local-secret' -H 'X-User-Id: 1'
```

## 미구현 API

아래는 설계만 있고 코드가 없다. 구현하면 필드 설명을 지우고 Swagger로 넘긴다.

| API | 내용 |
|---|---|
| `POST /api/v1/challenges/{challengeId}/end` | 챌린지 종료 (V2 예정) |
| `POST /api/v1/challenges/join` | 초대 코드로 참여 (V2 예정) |
| `GET /api/v1/challenges/{challengeId}/members` | 멤버 목록 조회 |
| `GET /api/v1/routines/today` | 오늘의 루틴 목록 |
| `GET /api/v1/statistics/me` | 개인 통계 |
| `GET /api/v1/statistics/challenges/{challengeId}` | 챌린지 통계 |
| `GET /api/v1/feed/challenges/{challengeId}` | 챌린지 피드 조회 |
| `POST /api/v1/feed/{feedCardId}/reactions` | 리액션 추가 |
| `DELETE /api/v1/feed/{feedCardId}/reactions/{reactionId}` | 리액션 취소 |
| `GET /api/v1/chat/rooms` | 내 채팅방 목록 |
| `GET /api/v1/chat/rooms/{roomId}` | 채팅방 상세 |
| `GET /api/v1/chat/rooms/{roomId}/messages` | 메시지 조회 (커서 기반) |
| `POST /api/v1/chat/rooms/{roomId}/read` | 읽음 처리 |
| `GET /api/v1/notifications` | 알림 목록 조회 |
| `PATCH /api/v1/notifications/{notificationId}/read` | 알림 읽음 처리 |
| `POST /api/v1/notifications/read-all` | 전체 읽음 처리 |
| `GET /api/v1/notifications/stream` | SSE 연결 |
| `GET /api/v1/notifications/settings` | 알림 설정 조회 |
| `PATCH /api/v1/notifications/settings` | 알림 설정 수정 |

---

## 공통 규약

### 공통 응답 DTO

모든 응답은 아래 단일 클래스로 통일한다.
`@JsonInclude(NON_NULL)` 적용으로 null 필드는 JSON 출력에서 생략된다.

```java
@Getter
@JsonInclude(JsonInclude.Include.NON_NULL)
@RequiredArgsConstructor
public class ApiResponse<T> {
    private final boolean success;
    private final String message;
    private final T data;           // 성공 시 존재, 실패 시 null → 생략
    private final String errorCode; // 실패 시 존재, 성공 시 null → 생략

    public static <T> ApiResponse<T> ok(String message, T data) {
        return new ApiResponse<>(true, message, data, null);
    }

    public static <T> ApiResponse<T> ok(String message) {
        return new ApiResponse<>(true, message, null, null);
    }

    public static <T> ApiResponse<T> fail(String errorCode, String message) {
        return new ApiResponse<>(false, message, null, errorCode);
    }
}
```

**성공 (data 있음)**
```json
{
  "success": true,
  "message": "챌린지 생성에 성공했습니다.",
  "data": { ... }
}
```

**성공 (data 없음)**
```json
{
  "success": true,
  "message": "탈퇴가 완료되었습니다."
}
```

**실패**
```json
{
  "success": false,
  "message": "챌린지를 찾을 수 없습니다.",
  "errorCode": "CHALLENGE_NOT_FOUND"
}
```

---

### HTTP 상태코드

| 코드 | 설명 | 공통 errorCode (도메인 코드는 `ErrorCode`) |
|---|---|---|
| 200 | 성공 (조회 / 수정 / 삭제) | — |
| 201 | 생성 성공 | — |
| 400 | 유효성 검사 실패 | `VALIDATION_FAILED` — `@Valid` 실패일 때만 `data`에 필드 → 문구 맵 |
| 400 | 요청 형식 오류 (깨진 JSON · 필수 헤더 · 파라미터 · 파트 누락 · 타입 오류) | `BAD_REQUEST` |
| 401 | 인증 실패 (토큰 없음 / 만료) | `UNAUTHORIZED` |
| 403 | 권한 없음 | `FORBIDDEN` |
| 404 | 리소스 없음 | 도메인별 `*_NOT_FOUND` |
| 404 | 경로 없음 | `NOT_FOUND` |
| 405 | 지원하지 않는 메서드 (`Allow` 헤더 포함) | `METHOD_NOT_ALLOWED` |
| 406 | 요청한 응답 형식(`Accept`)을 낼 수 없음 | `NOT_ACCEPTABLE` |
| 409 | 중복 / 충돌 | 도메인별 |
| 415 | 지원하지 않는 요청 형식 (`Accept` 헤더 포함) | `UNSUPPORTED_MEDIA_TYPE` |
| 429 | 요청 한도 초과 | `TOO_MANY_REQUESTS` |
| 500 | 예상 못 한 서버 오류 | `INTERNAL_SERVER_ERROR` |
| 503 | 일시적으로 처리 불가 | `SERVICE_UNAVAILABLE` |

- **프레임워크가 판별하는 클라이언트 요청 오류는 위의 4xx로 응답한다**(#217). 예외: 깨진 multipart(boundary 누락 등)는
  서버 I/O 실패와 구분되지 않아 500 `INTERNAL_SERVER_ERROR`다.
- 폴백: 공통 처리기가 받은 **프레임워크 예외(`ErrorResponse`)** 중 프레임워크 예외 매핑(400 · 404 · 405 · 406 · 415 → 위 공통 errorCode)에 없는 4xx는
  HTTP 상태를 그대로 두고 errorCode를 `BAD_REQUEST`로 둔다. 매핑 표: `docs/conventions/exception-handling.md` "프레임워크 예외".
  예: MVC에서 `ResponseStatusException(403)`을 던지면 403 + `BAD_REQUEST`다. 인증 · 권한 오류(`UNAUTHORIZED` · `FORBIDDEN`)는 이 경로가 아니다.
- 위 JSON 형식은 **서비스의 공통 · 전용 예외 처리기와 인증 필터**(게이트웨이 JWT 필터 · 서비스 `GatewayAuthFilter`의 401)가 쓰는 실패 응답에
  `Accept`와 상관없이 적용된다. `HEAD`는 본문이 없다. 게이트웨이 CORS 필터가 거부한 preflight(403)는 본문 없이 끝난다.
- `message`: 프레임워크 오류(위 공통 errorCode)는 정해진 한국어 문구, `BusinessException`은 던질 때 지정한 문구다.
- **API별 오류 응답은 OpenAPI 명세에 있다(#219).** 상태 코드마다 예시가 있고, 예시 이름은 대개 `errorCode`다. 본문 필드 검증
  실패만 `VALIDATION_FAILED_FIELDS`라는 이름으로 `VALIDATION_FAILED` 예시(`data`에 필드 → 문구 맵)와 나란히 있다. 예시의 `message`는
  `ErrorCode` 기본 문구라 실제 문구와 다를 수 있다 — 분기는 `errorCode`로 한다. 같은 코드가 나는 이유는 예시 설명에 있다.
  - 자동: 보호 API의 401 · `@Valid` 본문의 400 `VALIDATION_FAILED`(`data` 맵) · JSON 본문, 숫자 경로 변수 · 쿼리(목록은 원소 타입),
    필수 쿼리의 400 `BAD_REQUEST`
  - API마다 적지 않는 것: 429 · 503(게이트웨이) · 500 · 404 · 405 · 406 · 415 — 명세 첫머리에 한 번
- **게이트웨이는 서비스의 5xx를 바꾼다.** 서킷 필터(`statusCodes: 500 · 502 · 503 · 504`)가 서킷이 닫혀 있어도 이 응답을
  fallback으로 넘겨 `503 SERVICE_UNAVAILABLE` + 기본 문구가 된다. 4xx는 그대로다. 명세의 5xx(`FILE_UPLOAD_FAILED` · 실행 완료의 503 안내 문구)는
  **서비스가 내는 응답**이다(#219 선택지 0)
- 처리 방식 · 선언 방법: `docs/conventions/exception-handling.md`

---

## Gateway 라우팅

| 경로 패턴 | 라우팅 대상 |
|---|---|
| `/api/v1/auth/**` | user-service |
| `/api/v1/users/**` | user-service |
| `/api/v1/challenges/**` | challenge-service |
| `/api/v1/categories/**` | routine-service |
| `/api/v1/routine-templates/**` | routine-service |
| `/api/v1/routines/**` | routine-service |
| `/api/v1/routine-executions/**` | routine-service |
| `/api/v1/feed/**` | routine-service |
| `/api/v1/statistics/**` | routine-service |
| `/api/v1/chat/**` | chat-service |
| `/ws/chat/**` | chat-service (WebSocket) |
| `/api/v1/notifications/**` | notification-service |
| `GET /__docs/{service}` (**local만**) | 각 서비스 `/v3/api-docs` — Swagger UI 드롭다운이 쓴다. 토큰 없이 통과, Rate Limit은 IP 키로 소모 |

---

## 1. 인증 / 사용자 (User Service)

### 1-1. 인증

#### `POST /api/v1/auth/signup` — 회원가입
- Auth: ❌
- 필드 · 오류 응답: Swagger UI의 `user-service` 명세 · 스냅샷 [`docs/api/openapi/user-service.json`](../api/openapi/user-service.json)

- 성공 응답: `201`

---

#### `POST /api/v1/auth/login` — 로그인
- Auth: ❌
- 필드 · 오류 응답: Swagger UI의 `user-service` 명세 · 스냅샷 [`docs/api/openapi/user-service.json`](../api/openapi/user-service.json)

- 성공 응답: `200`
> Refresh Token은 응답 바디에 포함되지 않는다.  
> `Set-Cookie: refresh_token=<UUID>; HttpOnly; Secure; SameSite=Strict; Path=/api/v1/auth` 헤더로 전달된다.  
> Refresh Token은 opaque token(UUID)으로 Redis에 저장된다.

---

#### `POST /api/v1/auth/refresh` — 토큰 갱신
- Auth: ❌
- 필드 · 오류 응답: Swagger UI의 `user-service` 명세 · 스냅샷 [`docs/api/openapi/user-service.json`](../api/openapi/user-service.json)

> 요청 바디 없음. Refresh Token은 HttpOnly 쿠키(`refresh_token`)로 자동 전송된다.

- 성공 응답: `200`

---

#### `POST /api/v1/auth/logout` — 로그아웃
- Auth: ❌ — 게이트웨이 공개 경로다. Access Token이 아니라 `refresh_token` 쿠키로 세션을 찾아 지우고, 만료 쿠키(`Max-Age=0`)를 돌려준다
- 필드 · 오류 응답: Swagger UI의 `user-service` 명세 · 스냅샷 [`docs/api/openapi/user-service.json`](../api/openapi/user-service.json)

- 성공 응답: `200`

---

### 1-2. 사용자

#### `GET /api/v1/users/me` — 내 프로필 조회
- Auth: ✅
- 필드 · 오류 응답: Swagger UI의 `user-service` 명세 · 스냅샷 [`docs/api/openapi/user-service.json`](../api/openapi/user-service.json)

- 성공 응답: `200`

> `bio`가 null이면 클라이언트에서 한 줄 소개 영역을 미표시한다.  
> `createdAt` 기반 "함께한 지 N일째" 계산은 클라이언트에서 수행한다.  
> `nicknameChangeableAt`이 null이면 즉시 변경 가능, non-null이면 해당 시각 이후 변경 가능 (`nicknameUpdatedAt + 30일` 계산값).

---

#### `PATCH /api/v1/users/me` — 프로필 수정 (닉네임 + 한 줄 소개)
- Auth: ✅
- Content-Type: `application/json`
- 필드 · 오류 응답: Swagger UI의 `user-service` 명세 · 스냅샷 [`docs/api/openapi/user-service.json`](../api/openapi/user-service.json)

> `bio`를 빈 문자열 또는 null로 전송하면 소개가 삭제된다.  
> 닉네임 변경 후 30일 이내 재변경 시 `NICKNAME_CHANGE_COOLDOWN_ACTIVE` (409) 응답.  
> 쿨다운 기간은 `NICKNAME_COOLDOWN_DAYS` 환경변수로 조정 가능 (기본: 30일).

- 성공 응답: `200`

---

#### `PUT /api/v1/users/me/profile-image` — 프로필 이미지 생성/교체
- Auth: ✅
- Content-Type: `multipart/form-data`, 파트명 `image`(필수)
- 제약: MIME `image/jpeg` · `image/png` · `image/webp`, 최대 5MB. 파트가 없거나 비어 있으면 `400 EMPTY_FILE`
- 구현 이슈: #95
- 필드 · 오류 응답: Swagger UI의 `user-service` 명세 · 스냅샷 [`docs/api/openapi/user-service.json`](../api/openapi/user-service.json)

**구현 메모**
- 이미지 저장소의 객체 삭제/교체를 위해 `users.profile_image_object_key VARCHAR(500) NULL` 컬럼을 추가한다.
- `profileImageUrl`은 클라이언트 표시용 URL이며, `profileImageObjectKey`는 S3 등 object storage 내부 객체 식별자로 사용한다.
- 저장 key 규칙: `profile-images/{yyyy}/{MM}/{uuid}.{ext}` (매 업로드마다 새 key 발급 → 이전 객체는 트랜잭션 커밋 이후 best-effort 삭제)
- MIME 타입과 파일 시그니처를 함께 검증한다.
- 응답 바디는 `GET`/`PATCH /me` 와 동일한 전체 프로필(`ProfileResponse`)을 반환한다.

- 성공 응답: `200`

---

#### `DELETE /api/v1/users/me/profile-image` — 프로필 이미지 삭제
- Auth: ✅
- 구현 이슈: #95
- 필드 · 오류 응답: Swagger UI의 `user-service` 명세 · 스냅샷 [`docs/api/openapi/user-service.json`](../api/openapi/user-service.json)

삭제 시 DB의 `profile_image_url`, `profile_image_object_key`를 함께 `NULL`로 변경하고, 트랜잭션 커밋 이후 storage 객체를 best-effort 삭제한다. 이미지가 없으면 no-op. 응답은 전체 프로필(`ProfileResponse`)을 반환한다.

- 성공 응답: `200`

---

#### `DELETE /api/v1/users/me` — 회원 탈퇴 [v2]
- Auth: ✅
- `is_active = false` 소프트 딜리트, 이메일/닉네임 재사용 불가
- 필드 · 오류 응답: Swagger UI의 `user-service` 명세 · 스냅샷 [`docs/api/openapi/user-service.json`](../api/openapi/user-service.json)

- 성공 응답: `200`

---

## 2. 챌린지 (Challenge Service)

### 2-1. 챌린지 CRUD

#### `POST /api/v1/challenges` — 챌린지 생성
- Auth: ✅
- MVP 값 제약 (#160)
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

| 필드 | 제약 |
|---|---|
| `isPublic` | **`false`면 `400`.** MVP는 공개 챌린지만 만들 수 있다 (필드는 v2를 위해 남겨 둔다) |
| `maxMembers` | **2 ~ 20** |
| `startedAt` · `endedAt` | 시작일은 오늘 이후, 종료일 ≥ 시작일, **기간 최대 100일** |

> 기간은 **시작일과 종료일을 모두 포함해** 센다 — `2025-02-01 ~ 2025-05-11`이 정확히 100일이다.
> `challenge_member_summary.total_scheduled = ended_at - started_at + 1`과 같은 기준이다.

> 루틴 정의(`routineTitle`, `scheduleType`, `daysOfWeek`, `targetCount`)도 함께 입력한다. **challenge-service가 `challenges`에 저장하고**
> 챌린지가 시작될 때 `challenge.started` 이벤트로 routine-service에 전달한다 (ADR-0044, #167). 카테고리는 챌린지의 `categoryCode`를 그대로 쓴다.
>
> | `scheduleType` | `daysOfWeek` | `targetCount` |
> |---|---|---|
> | `DAILY`(매일) | `null` | `null` |
> | `SPECIFIC_DAYS`(요일 지정) | MON~SUN 코드 1개 이상 | `null` |
> | `WEEKLY_COUNT`(주 N회) | `null` | **1~6** |
> | `MONTHLY_COUNT`(월 N회) | `null` | **1~28** |
>
> 어긋나면 `400 VALIDATION_FAILED`. `challenges.ck_challenges_schedule`(routine-service `ck_rt_schedule`과 같은 규칙)을 요청 계층에서 미러링한다.
> 시작 전 참여가 사전 동의이므로 챌린지도 `SPECIFIC_DAYS`를 쓸 수 있다 (ADR-0039 §2.3, 2026-08-29 개정).
> 선호 수행 시각은 챌린지 생성 시 입력받지 않는다. 챌린지 루틴은 모든 멤버에게 동일하지만(ADR-0026), 알림 시각은 개인 일과에 종속되므로 멤버 각자가 본인 `routines` 인스턴스에서 설정한다 (ADR-0035).

- 성공 응답: `201`

---

#### `GET /api/v1/challenges` — 공개 챌린지 목록 조회
- Auth: ✅
- Query: `page`(기본 0), `size`(기본 20), `keyword`, `categoryCode`(반복 · `categoryCode[]` 반복), `sort`(`LATEST`/`IMMINENT`/`POPULAR`)
  - 빈 `page` · `size`는 기본값, 앞뒤 공백은 지운다. 공백뿐인 `page` · `size`는 400. 공백뿐인 `sort`는 값 없음
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

> MVP: `status`는 `WAITING`으로 고정되며 쿼리 파라미터로 변경할 수 없다. 진행 중인 챌린지(ACTIVE)는 목록에 노출되지 않는다.
> `keyword`, `categoryCode`, 정렬 옵션은 #120에서 Querydsl 동적 쿼리와 함께 구현했다.
> v2에서 리더가 `joinableUntilPercent`를 설정하면 ACTIVE 상태 챌린지도 조건부 노출된다 (`product-planning.md` 9.3.2 참고).

- 성공 응답: `200`

**쿼리 오류 문구**(#225) — `400 VALIDATION_FAILED`, 첫 오류 하나가 최상위 `message`. page와 size를 모두 숫자로 바꾼 뒤 범위를 본다
- page · size — "page는 숫자여야 합니다." · "page는 0 이상이어야 합니다." · "page는 필수입니다."(공백뿐), size도 같은 형식("size는 1 이상이어야 합니다.")
- sort — "sort는 LATEST, IMMINENT, POPULAR 중 하나여야 합니다."

---

#### `GET /api/v1/challenges/me` — 내 챌린지 목록
- Auth: ✅
- Query: 공개 목록과 같다(`page` · `size` · `keyword` · `categoryCode`) + `status`(`WAITING`/`ACTIVE`/`ENDED`), `sort`(내 챌린지 정렬)
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

- 성공 응답: `200` — 위와 동일한 페이징 구조

**쿼리 오류 문구**(#225) — `400 VALIDATION_FAILED`, 첫 오류 하나가 최상위 `message`. 순서: page · size → status → sort
- page · size — 공개 목록과 같다 / status — "status는 WAITING, ACTIVE, ENDED 중 하나여야 합니다." / sort — 허용값 목록 문구
- `status=ENDED&sort=END_IMMINENT` — 조회 규칙이라 서비스가 거부한다. "종료 임박순은 종료된 챌린지와 함께 조회할 수 없습니다."
<!-- TODO: 후속 이슈 - status 필터, myStatus(ACTIVE/LEFT) 필드 추가 필요 -->

---

#### `GET /api/v1/challenges/{challengeId}` — 챌린지 상세 조회
- Auth: ✅
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

- 성공 응답: `200`

---

#### `PATCH /api/v1/challenges/{challengeId}` — 챌린지 수정
- Auth: ✅ (LEADER만)
- 수정 정책은 필드 유형과 활성 멤버 수에 따라 달라진다.
- 상세 정책: `docs/requirements/challenge-update-policy.md`
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

**isPublic 수정 정책**

**MVP에서는 `isPublic: false` 요청 자체를 `400`으로 거부한다 (#160).** 생성만 막으면 "공개로 만든 뒤
비공개로 전환"으로 우회되기 때문에 `PATCH`도 함께 막는다. 아래 표는 **v2에서 비공개를 열었을 때** 적용된다.

| 상태 | 멤버 수 | 비공개→공개 | 공개→비공개 |
|---|---|:---:|:---:|
| WAITING / ACTIVE | 1명 (방장만) | ✅ | ⛔ MVP 차단 (v2: ✅ 초대코드 자동생성) |
| WAITING / ACTIVE | 2명 이상 | ✅ | ❌ |
| ENDED | 무관 | ❌ | ❌ |

- 비공개→공개 전환은 MVP에서도 허용한다 (이미 만들어진 비공개 챌린지를 여는 방향).
- 비공개→공개 전환 시 기존 `inviteCode` 유지 (다시 비공개 전환 시 재사용).
- 공개→비공개 전환 시 `inviteCode`가 없으면 자동 생성.

**그 외 필드 수정 정책** (`title`, `description`, `maxMembers`, `startedAt`, `endedAt`, `routineTitle`)
- `WAITING` 상태인 챌린지만 수정 가능하다.
  - **방장 혼자 (1명)**: 위 필드 모두 수정 가능. `routineTitle`은 `challenges`를 로컬 UPDATE한다 (#167).
  - **멤버 2명 이상**: `description`과 `maxMembers` 증가만 허용. 나머지(`routineTitle` 포함) 변경 시 `400` 반환.
  - **항상 변경 불가**: `categoryCode`, `scheduleType`, `daysOfWeek`, `targetCount`, `creatorUserId` — 요청 필드 자체가 없다.
- 날짜 제약:
  - `startedAt`은 오늘 이후로만 변경 가능하며, 반드시 `endedAt`보다 빨라야 한다.
  - `endedAt`은 `startedAt` 이후로만 변경 가능하다.
  - **최종 기간은 시작일 포함 100일 이하여야 한다.** 한쪽 날짜만 보내면 나머지는 저장된 값을 쓰므로,
    `endedAt`만 보낸 연장 요청도 병합 후 기간으로 판정한다 (#160).
- `maxMembers`는 **20 이하**여야 한다 (#160).

- 성공 응답: `200`

---

#### `PUT /api/v1/challenges/{challengeId}/image` — 챌린지 대표 이미지 생성/교체
- Auth: ✅ (LEADER만)
- `multipart/form-data`, 파트명 `image`
- 제약: MIME `image/jpeg`·`image/png`·`image/webp`, 최대 5MB, 매직넘버 시그니처 검증
- 저장 key 규칙: `challenge-images/{yyyy}/{MM}/{uuid}.{ext}` (매 업로드마다 새 key 발급 → 이전 객체는 트랜잭션 커밋 이후 best-effort 삭제)
- 응답은 갱신된 챌린지 상세(`imageUrl` 포함)
- 구현 이슈: #142
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

- 성공 응답: `200`

---

#### `DELETE /api/v1/challenges/{challengeId}/image` — 챌린지 대표 이미지 삭제
- Auth: ✅ (LEADER만)
- DB의 `image_url`/`image_object_key`를 NULL로 변경하고, 트랜잭션 커밋 이후 storage 객체를 best-effort 삭제한다.
- 응답은 갱신된 챌린지 상세(`imageUrl`은 `null`)
- 구현 이슈: #142
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

- 성공 응답: `200`

---

<!-- POST-MVP: DELETE /api/v1/challenges/{challengeId} — 챌린지 삭제 기능은 MVP 범위에서 제외. 추후 구현 시 LEADER만 가능, 활성 멤버 존재 시 제한 여부 정책 결정 필요 -->

#### `POST /api/v1/challenges/{challengeId}/end` — 챌린지 종료 (V2 예정)
- Auth: ✅ (LEADER만)

> MVP 범위에서는 구현하지 않는다. V2에서 상태 전이 정책과 함께 구현한다.

**Response** `200`
```json
{
  "success": true,
  "message": "챌린지가 종료되었습니다.",
  "data": {
    "challengeId": 1,
    "status": "ENDED"
  }
}
```

---

### 2-2. 챌린지 멤버

#### `POST /api/v1/challenges/{challengeId}/members` — 공개 챌린지 참여 (재참여 포함)
- Auth: ✅
- 이전에 탈퇴한 공개 대기 챌린지도 재참여 가능 (정원·상태·강퇴 여부 검증)
- 재참여 시 이전 수행 기록은 유지되며 기존 멤버십 행의 상태와 참여 시각을 갱신
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

- 성공 응답: `201`

---

#### `POST /api/v1/challenges/join` — 초대 코드로 참여 (V2 예정)
- Auth: ✅

> MVP 범위에서는 구현하지 않는다. **MVP는 비공개 챌린지 생성 자체를 막으므로(#160) `invite_code`가 발급되는 경로가 없다.** V2에서 비공개 생성을 열 때 링크 공유 기반 초대(`https://routinely.app/challenges/join/{invite_code}`)로 활용한다 (ADR-0031).

**Request**
```json
{
  "inviteCode": "ABC123"
}
```

**Response** `201` — 위와 동일

---

#### `POST /api/v1/challenges/{challengeId}/members/me/leave` — 챌린지 탈퇴
- Auth: ✅
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

**Request** (선택 — 본문이 없어도 된다, #159)
```json
{
  "newLeaderUserId": 42
}
```

- 성공 응답: `200`

**행위 규칙 (#159).** 일반 멤버는 어떤 상태에서든 자기만 `LEFT`가 된다. 방장은 **탈퇴 직전 챌린지 상태 × 탈퇴 직전 활성 인원(방장 포함)** 으로 갈린다.

| | 방장 혼자 | 둘 이상 |
|---|---|---|
| `WAITING` | **하드 삭제** — 챌린지 · 멤버(과거 `LEFT` 포함) · 랭킹 행을 지운다. `challenge.member.left`를 발행하지 않는다. 이후 조회는 `404` | **승계** |
| `ACTIVE` | `ENDED`로 전환 | **승계** |
| `ENDED` | 그대로 `ENDED` | **승계** (같은 규칙) |

- **승계 대상:** `newLeaderUserId`가 있으면 그 사람, 없거나 `null`이면 `joinedAt`이 가장 이른 활성 멤버(동률이면 멤버 행 `id`가 작은 쪽)
- **지목 검증 — `400 VALIDATION_FAILED`:** `newLeaderUserId`를 보냈는데 ① 요청자가 방장이 아니다 ② 대상이 자기 자신이다 ③ 대상이 이 챌린지의 다른 활성 멤버가 아니다(없음 · 나감 · 혼자 남은 방장의 지목 포함). 검증은 모든 변경보다 먼저 하므로 실패하면 역할 · 멤버십 · 이벤트가 그대로다
- **형식 — `400 BAD_REQUEST`:** `newLeaderUserId`는 JSON 정수나 `null`만 받는다. `42.9` · `"42"` · `""` · `true` · `long` 범위를 넘는 수는 바꿔 받지 않고 본문을 읽을 수 없는 요청으로 거절한다 — 소수를 잘라 다른 사람을 지목하거나, 빈 문자열이 미지정이 되어 시작 전 챌린지가 삭제되지 않게 한다
- **하드 삭제의 DB 밖 자원:** 대표 이미지(S3)와 랭킹 키(Redis `ranking:{challengeId}`)는 **커밋 뒤에** 지운다. 실패하면 경고 로그만 남기고 응답은 `200`이다(고아 파일 · 키를 감수한다 — 챌린지가 없어 읽히지 않는다)

---

<!-- V2: DELETE /api/v1/challenges/{challengeId}/members/{userId} — 멤버 강제 퇴장(kick)은 ADR-0031 기준 후속 범위에서 구현 -->

#### `GET /api/v1/challenges/{challengeId}/members` — 멤버 목록 조회
- Auth: ✅ 활성 멤버만 조회 — 아니면 `403 NOT_CHALLENGE_MEMBER`
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)
- **활성 멤버만** 돌려준다. 나갔거나 강퇴된 멤버는 빠지고, `status`는 항상 `ACTIVE`다(ADR-0042 §2.5)
- 시작 전 · 진행 중 · 종료된 챌린지에서 모두 조회된다. 없거나 하드 삭제된 챌린지는 `404 CHALLENGE_NOT_FOUND`
- 정렬: `joinedAt` 오름차순, 같으면 멤버 행 `id` 오름차순 — 자동 승계와 같은 순서라 방장을 뺀 첫 사람이 다음 승계 대상이다
- 이름이 비는 경우: 아래 **사용자 이름 필드**

**Response** `200`
```json
{
  "success": true,
  "message": "멤버 목록이 조회되었습니다.",
  "data": [
    {
      "userId": 1,
      "nickname": "김루틴",
      "profileImageUrl": "https://cdn.example.com/profile/1.png",
      "withdrawn": false,
      "role": "LEADER",
      "status": "ACTIVE",
      "joinedAt": "2025-01-15T10:00:00"
    }
  ]
}
```

**사용자 이름 필드** (#153) — 멤버 목록과 랭킹(`rankings` · `myRanking`)이 함께 쓴다

| 상황 | `nickname` | `profileImageUrl` | `withdrawn` |
|---|---|---|---|
| 활성 사용자 | 닉네임 | URL, 등록하지 않았으면 `null` | `false` |
| 탈퇴한 사용자 — 화면은 "탈퇴한 사용자"로 표시 | `null` | `null` | `true` |
| 이름을 가져오지 못함(user-service 장애 · 없는 사용자) | `null` | `null` | `false` |

> user-service가 죽거나 느려도 두 API는 `200`이고 이름만 빈다. `userId` · 역할 · 점수는 그대로라 이름이 비어 있어도 `userId`로 방장을 지목할 수 있다.

---

#### GET /api/v1/challenges/{challengeId}/ranking — 챌린지 내 랭킹
- Auth: ✅ 활성 멤버만 조회
- 인정 횟수 내림차순 공동 등수. 동점 나열은 last_completed_at 오름차순(NULL 마지막), 이후 userId.
- #61: 응답의 achievementRate를 정수 acceptedCount로 교체한다.
- 필드 · 오류 응답: Swagger UI의 `challenge-service` 명세 · 스냅샷 [`docs/api/openapi/challenge-service.json`](../api/openapi/challenge-service.json)

- Query: `limit`(기본 3, 1~200). 빈 값은 기본값
- 성공 응답: `200` — 전체 순위(`rankings`)와 내 순위(`myRanking`), 멤버 수(`totalMembers`)
- `rankings` · `myRanking`에 `nickname` · `profileImageUrl` · `withdrawn`이 붙는다(#153). 의미는 멤버 목록의 **사용자 이름 필드**와 같다

**쿼리 오류 문구**(#225) — `400 VALIDATION_FAILED`, 최상위 `message`
- "limit는 숫자여야 합니다." · "limit은 1 이상이어야 합니다." · "limit은 200 이하여야 합니다." · "limit는 필수입니다."(공백뿐)

---

## 3. 루틴 (Routine Service)

### 3-0. 카테고리

#### `GET /api/v1/categories` — 카테고리 목록 조회
- Auth: ✅
- 챌린지/루틴 생성 화면 카테고리 드롭다운에서 사용한다.
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

- 성공 응답: `200`

---

### 3-1. 루틴 템플릿

#### `POST /api/v1/routine-templates` — 루틴 템플릿 생성
- Auth: ✅
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

> 템플릿은 **사용자가 저장한 틀 전용**이다. 챌린지 루틴 정의는 challenge-service가 소유하고 템플릿을 만들지 않는다 (ADR-0044, #167).  
> 선호 수행 시각(`preferredTime`)·선호 요일(`preferredDays`)은 템플릿(정의)이 아니라 루틴 인스턴스 속성이다. 시각은 `POST /api/v1/routines` 또는 `PATCH /api/v1/routines/{routineId}`에서, 선호 요일은 `PATCH`에서 설정한다 (ADR-0035, ADR-0039).  
> **`scheduleType` (ADR-0039)**:  
> - `DAILY`(매일) — `daysOfWeek`/`targetCount` 모두 생략  
> - `SPECIFIC_DAYS`(요일 지정·강제) — `daysOfWeek`(MON~SUN 배열) 필수, `targetCount` 생략. 지정 요일에 수행하지 않으면 결석(MISSED)  
> - `WEEKLY_COUNT`(주 N회) / `MONTHLY_COUNT`(월 N회) — `targetCount` 필수(≥1), `daysOfWeek` 생략. 아무 날이나 수행 가능(유연)

- 성공 응답: `201`

---

#### `GET /api/v1/routine-templates` — 내 루틴 템플릿 목록
- Auth: ✅
- Query: `categoryCode` (선택)
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

> 본인의 미삭제 템플릿을 반환한다.  
> 정렬: 최신 생성 순 (id 내림차순).

- 성공 응답: `200`

---

#### `GET /api/v1/routine-templates/{templateId}` — 루틴 템플릿 상세
- Auth: ✅ (소유자만)
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

- 성공 응답: `200`

---

#### `PATCH /api/v1/routine-templates/{templateId}` — 루틴 템플릿 수정
- Auth: ✅ (소유자만)
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

- 부분 수정 — 보낸 필드만 변경한다. 수정할 값이 하나도 없으면 400 `VALIDATION_FAILED`(`data`의 `anyFieldProvided` 키 —
  `UpdateRoutineTemplateRequest.isAnyFieldProvided`)

> 템플릿은 루틴의 정의(`title`, `categoryCode`, `scheduleType`, `daysOfWeek`, `targetCount`)만 수정한다. 선호 수행 시각·요일은 `PATCH /api/v1/routines/{routineId}`에서 수정한다 (ADR-0035, ADR-0039).  
> 스케줄은 항상 한 묶음으로 수정한다 — `daysOfWeek`/`targetCount`는 `scheduleType`과 함께만 보낼 수 있고, 유형별 정합성(`SPECIFIC_DAYS`→`daysOfWeek`, `WEEKLY_COUNT`/`MONTHLY_COUNT`→`targetCount`, `DAILY`→둘 다 없음)을 지켜야 한다 (`ck_rt_schedule` 제약 미러링).

- 성공 응답: `200` — 수정 후 전체 템플릿 반환

---

#### `DELETE /api/v1/routine-templates/{templateId}` — 루틴 템플릿 삭제 (소프트)
- Auth: ✅ (소유자만)
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

> 물리 삭제하지 않고 `is_deleted = true` + `deleted_at`만 기록한다.

- 성공 응답: `200`

> 구현 이슈: #55

---

### 3-2. 루틴 (활성 인스턴스)

#### `POST /api/v1/routines` — 루틴 시작
- Auth: ✅
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

**직접 정의 입력도 가능** — `routineTemplateId` 대신 아래 필드를 보낸다. 둘 다 주거나 둘 다 없으면 400.
```json
{
  "title": "아침 물 한 잔",
  "categoryCode": "HEALTH",
  "scheduleType": "DAILY",
  "startedAt": "2026-09-14"
}
```
- 정의는 `title`(1~100자), `categoryCode`(1~30자), `scheduleType`, `daysOfWeek`, `targetCount`다.
- `DAILY`는 요일·횟수 없음, `SPECIFIC_DAYS`는 MON~SUN 요일 목록 필수, 빈도형은 목표 횟수 필수.
- `WEEKLY_COUNT`는 1~6회, `MONTHLY_COUNT`는 1~28회다. 템플릿에도 같은 제약을 적용한다.
- `startedAt`은 서울 날짜 기준 오늘부터 90일 전까지 허용하며 미래 시작도 가능하다.
- `endedAt`은 선택이고 `null`이면 무기한. 지정하면 시작일 이상이며 양 끝 포함 최대 366일이다.
- 루틴은 정의를 복사해 저장한다. 이후 템플릿 수정·소프트 삭제는 기존 루틴에 영향을 주지 않는다.

> **개인 루틴만** 시작한다. 요청의 `routineTemplateId`는 요청자 본인 소유의 개인 템플릿이어야 한다.
> 챌린지 루틴 인스턴스는 이 API로 만들지 않는다 — `challenge.started` 수신 시 `preferredTime = null`로 자동 생성되며, 멤버가 이후 `PATCH /api/v1/routines/{routineId}`(#139)로 설정한다 (ADR-0032, ADR-0035).
> `preferredTime`(HH:mm:ss)은 알림 발송 기준 시각이며 선택값이다. 생략(`null`)하면 리마인더를 발송하지 않는다.
> **선호 요일(`preferredDays`)은 이 API에서 받지 않는다** — 루틴 시작 후 `PATCH /api/v1/routines/{routineId}`에서 설정한다. 응답에는 현재 값(생성 직후 `null`)이 포함된다 (ADR-0039).

- 성공 응답: `201`

> 구현 이슈: #56 · #57

---

#### `GET /api/v1/routines` — 내 루틴 목록
- Auth: ✅
- Query: `isActive` (true/false, 선택), `challengeId` (선택)
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

> 본인 루틴(개인 + 챌린지) 전체를 최신 생성 순(id 내림차순)으로 반환한다. `title`은 기반 템플릿 이름이다.

- 성공 응답: `200`

**쿼리 오류 문구**(#225) — `400 VALIDATION_FAILED`, 최상위 `message`
  - "isActive는 true 또는 false여야 합니다."(대소문자 무시, `yes` · `1`은 거부)
  - "challengeId는 숫자여야 합니다."
  - 공백뿐인 값은 값 없음(필터 없음)으로 본다

> 구현 이슈: #56

---

#### `GET /api/v1/routines/today` — 오늘의 루틴 목록
- Auth: ✅

**Response** `200`
```json
{
  "success": true,
  "message": "오늘의 루틴 목록이 조회되었습니다.",
  "data": [
    {
      "routineId": 1,
      "executionId": 101,
      "title": "아침 달리기",
      "category": "EXERCISE",
      "preferredTime": "07:00:00",
      "scheduledDate": "2025-02-15",
      "status": "PENDING",
      "completedAt": null
    }
  ]
}
```

---

#### `PATCH /api/v1/routines/{routineId}` — 루틴 정의·기간·선호 설정 수정
- Auth: ✅
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

- 모든 필드는 선택이다. 생략 또는 `null`은 기존 값을 유지한다.

| 필드 | 개인 루틴 | 챌린지 루틴 |
|---|---|---|
| `title`, `categoryCode` | 수정 가능 | 403 |
| `scheduleType`, `daysOfWeek`, `targetCount` | 완료 기록 0건일 때만 | 403 |
| `startedAt` | 완료 기록 0건일 때만, 오늘부터 90일 전까지 | 403 |
| `endedAt` | 시작일 포함 366일 이내, 마지막 완료일 이상 | 403 |
| `preferredTime`, `preferredDays` | 수정 가능 | 수정 가능 |

- 스케줄 수정은 유형과 그에 맞는 요일/목표 횟수 전체를 보낸다. 유형을 바꾸면 이전 유형의 값은 제거된다.
- 해제는 `clearEndedAt`, `clearPreferredTime`, `clearPreferredDays`를 `true`로 보낸다.
  해제 옵션과 해당 값을 함께 보내면 400. 빈 `preferredDays` 대신 명시적 해제를 사용한다.
- 제목만 보내도 선호 설정은 유지된다. 선호 요일은 알림/표시용이고 완료 요일을 제한하지 않는다.
- 주기·시작일은 완료 기록이 한 건이라도 있으면 `400 VALIDATION_FAILED`다. 과거 MISSED 판정이
  통째로 뒤집히기 때문이다(ADR-0040). 정의를 바꾸려면 루틴을 중단하고 새로 시작한다.

- 성공 응답: `200` — `message: "루틴이 수정되었습니다."`, `data`는 루틴 생성·목록과 같은 `RoutineResponse`다.
`categoryCode`, `scheduleType`, `daysOfWeek`, `targetCount`도 루틴 자체 정의로 반환한다.

---

#### `DELETE /api/v1/routines/{routineId}` — 루틴 중단
- Auth: ✅ (소유자만)
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

> 물리 삭제하지 않고 `is_active = false`로 전환한다(중단). 이미 중단된 루틴에 대해서도 멱등하게 동작한다.
> 중단한 루틴은 "오늘 할 일" 파생과 달성률 집계에서 빠지고 완료 이력만 남는다 (ADR-0038).
>
> **개인 루틴만 중단할 수 있다.** 챌린지 루틴은 `403 FORBIDDEN` — 모든 참여자에게 고정으로 적용되고
> (ADR-0036) 인스턴스가 멤버 수만큼 존재해 한 사람이 내려도 챌린지가 끝나지 않는다. 중단을 허용하면
> 랭킹에서 조용히 이탈하는 통로가 되므로, 챌린지에서 빠지는 수단은 챌린지 탈퇴 하나로 둔다.

- 성공 응답: `200`

> 구현 이슈: #56

---

### 3-3. 루틴 실행 기록 (sparse 저장, ADR-0038)

> 사용자가 명시적으로 남긴 행동(현재는 완료)만 저장하고, PENDING/MISSED는 저장하지 않고 스케줄 due
> 판정(ADR-0039)으로 조회 시 파생한다. 행이 사전에 없으므로 완료 대상은 `executionId`가 아니라
> `routineId + date`로 지정한다.
>
> **백필 허용** — 완료·완료 취소는 아직 오지 않은 날만 아니면 수행 기간 내 어느 날짜든 가능하다.
> 깜빡한 하루를 나중에 채우면 그 자리의 MISSED는 자동으로 사라진다.
>
> **중단(비활성) 루틴** — 완료 이력만 조회되고 PENDING/MISSED/UNRECORDED는 파생되지 않는다. 완료는 거부, 취소는 허용.

#### `GET /api/v1/routine-executions` — 실행 기록 조회 (완료 + 파생 병합)
- Auth: ✅
- Query: `date` (YYYY-MM-DD) **또는** `startDate`+`endDate` (둘 중 하나 필수, 함께 사용 불가, 최대 366일),
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)
  `routineId`(선택), `status`(선택: `PENDING`/`COMPLETED`/`MISSED` — `UNRECORDED`는 받지 않는다, `400 VALIDATION_FAILED`)
- 입력 오류 — `400 VALIDATION_FAILED`, 첫 오류 하나가 최상위 `message`(#225). 아래 순서로 검사한다
  | 순서 | 문구 | 조건 |
  |:-:|---|---|
  | 1 | "date는 startDate/endDate와 함께 사용할 수 없습니다." | `date`와 함께 `startDate`나 `endDate`가 **하나라도** 옴(빈 값도 온 것) |
  | 2 | "{필드}는 YYYY-MM-DD 형식이어야 합니다." | 형식이 틀리거나 없는 날짜(`2026-02-30`). `startDate`를 `endDate`보다 먼저 본다. **범위 날짜 없이 보낸 빈 `date` · 공백뿐인 `date`도 형식 오류다**(파라미터는 온 것, `routineId` · `status`와는 무관) |
  | 3 | "date 또는 startDate와 endDate가 모두 필요합니다." | `date`가 없고 범위 날짜가 하나라도 없거나 공백뿐 |
  | 4 | "startDate는 endDate보다 늦을 수 없습니다." | |
  | 5 | "조회 기간은 366일을 초과할 수 없습니다." | 양 끝 포함 366일까지 허용 |
  | 6 | "routineId는 숫자여야 합니다." | long이 아님(오버플로 포함) |
  | 7 | "status는 PENDING, COMPLETED, MISSED 중 하나여야 합니다." | 허용값 밖(대소문자 구분) |

  앞뒤 공백은 지운다. 공백뿐인 `routineId` · `status`는 값 없음이다
- 응답 `status` (#221) — 필터보다 값이 하나 많다
  | 값 | 뜻 | 나오는 곳 |
  |---|---|---|
  | `PENDING` | 수행 가능 · 예정 | 오늘(수행 가능일) · 미래 의무일 |
  | `COMPLETED` | 완료 (저장된 행) | 완료한 날 |
  | `MISSED` | 지난 의무일의 미완료 | `DAILY` · `SPECIFIC_DAYS` 지정 요일 |
  | `UNRECORDED` | **기록 없음 — 결석이 아니다** | `WEEKLY_COUNT` · `MONTHLY_COUNT`의 지난 미완료일 |
  빈도형은 지난 미완료일마다 `UNRECORDED` 행이 하나씩 온다(한 달 조회 시 루틴당 최대 31행). 인증할 수 있는지는 `backfillable`이 말한다.
  지정형의 비수행 요일과 빈도형의 미래일은 지금처럼 행이 없다.
- `executionId`/`feedCardId`/`completedAt`/`photoUrl`/`memo`는 저장된 완료 기록에만 있고, 파생 PENDING/MISSED/UNRECORDED에서는 `null`
- `backfillable` (#58) — **이 날짜를 지금 인증할 수 있는가.** 프론트는 이 값으로 인증 버튼만 켜고 끄며 날짜 계산을 하지 않는다.
  기준 "오늘"은 서버 시계(`Asia/Seoul`)다.
  - 미래 날짜 · 중단한 루틴 → `false`
  - 챌린지 루틴 → 백필 창(오늘 + 지난 3일, `date >= today - 3`) 안이면 `true`
    단, 챌린지가 종료됐으면(루틴 종료일 < 오늘) 창 안이어도 `false` — 완료 API가 `409 CHALLENGE_ALREADY_ENDED`로 거부하기 때문
  - 개인 루틴 → 창 제한 없음(수행 기간 안의 행이면 `true`)
  - `COMPLETED` 행도 같은 규칙으로 계산한다 — 취소 후 다시 인증할 수 있는지를 뜻한다.
    **완료 취소 가능 여부와는 무관하다**(취소는 날짜 제한이 없다)
  - `UNRECORDED` 행(#221)도 같은 규칙이다 — 챌린지 빈도형은 창 안 지난 날만 `true`, 개인 빈도형은 `true`
  - **판정 범위** — 이 값은 routine-service의 로컬 데이터로만 계산한다(원격 호출 없음). 완료 API는 그 뒤에
    challenge-service로 챌린지 상태 · 멤버 여부를 한 번 더 확인하므로, 다음 경우 `true`여도 완료가 거부될 수 있다:
    탈퇴한 멤버 `403 NOT_CHALLENGE_MEMBER`(`challenge.member.left` 소비 #158 전까지) · 조기 종료 `409` · 장애 `503`.
    반대로 챌린지 종료일 다음 날 자정 직후에는 `false`인데 완료가 성공할 수 있다(종료 전이 직전의 틈)

- 성공 응답: `200`

---

#### `POST /api/v1/routines/{routineId}/executions/{date}/complete` — 루틴 완료 처리
- Auth: ✅
- Content-Type: `multipart/form-data` — `photo`(파일, 선택), `memo`(텍스트, 선택)
- `{date}`는 **미래가 아니어야** 하고(지난 날짜 허용 — 백필), 루틴 수행 기간 내·수행 가능 요일이어야 하며,
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)
  이미 완료면 `409 EXECUTION_ALREADY_COMPLETED`
- 중단한 루틴은 완료할 수 없다 (`400 VALIDATION_FAILED`)
- **챌린지 루틴** (#58) — 백필은 **오늘 + 지난 3일**(`date >= today - 3`, `Asia/Seoul`)까지만. 개인 루틴은 제한 없음.
  먼저 challenge-service `GetChallengeContext`로 챌린지가 ACTIVE이고 사용자가 활성 멤버인지 확인한 뒤(트랜잭션 밖) 날짜·중복 검증을 한다.
  그래서 챌린지 상태 오류가 날짜 오류보다 먼저 난다 — 예: 챌린지가 끝난 뒤의 날짜는 `409 CHALLENGE_ALREADY_ENDED`.
  challenge-service 장애 시 **인증을 막는다(Fail Closed)** — 지난 날짜는 창 안에서 다시 인증할 수 있다.
  거부된 요청은 사진 업로드·실행 기록·피드 카드·Outbox 어느 것도 남기지 않는다.

  | 상황 | 응답 |
  |---|---|
  | 백필 창 밖 (지난 4일 이상) | `400 EXECUTION_BACKFILL_WINDOW_EXCEEDED` |
  | 챌린지 종료일 이후 날짜 | 챌린지가 `ENDED`면 `409 CHALLENGE_ALREADY_ENDED`. 아직 `ACTIVE`로 남아 있으면 `400 VALIDATION_FAILED` "루틴 수행 기간이 아닙니다." (창 검사보다 먼저) |
  | 챌린지 시작 전 (`WAITING`) | `409 CHALLENGE_NOT_STARTED` |
  | 챌린지 종료 (`ENDED`) | `409 CHALLENGE_ALREADY_ENDED` |
  | 활성 멤버가 아님 (탈퇴) | `403 NOT_CHALLENGE_MEMBER` |
  | 챌린지 없음 | `404 CHALLENGE_NOT_FOUND` |
  | challenge-service 장애 · 서킷 OPEN | `503 SERVICE_UNAVAILABLE` (날짜 검증보다 먼저). 서비스 문구는 다시 인증할 수 있는 기간을 알려 주지만 게이트웨이를 거치면 기본 문구다("HTTP 상태코드") |
  | 챌린지 루틴인데 종료일이 비어 있음 (데이터 이상) | `500 INTERNAL_SERVER_ERROR` |
- 메모: 최대 500자. 사진·메모는 `feed_cards`에서 읽으며 완료 사실에는 중복 저장하지 않는다.
- 사진: `image/jpeg`·`image/png`·`image/webp`, 5MB 이하, 매직넘버 검증. multipart 전체 요청은 헤더·메모를 포함해 6MB 이하.

- 성공 응답: `200`

---

#### `DELETE /api/v1/routines/{routineId}/executions/{date}/complete` — 완료 취소
- Auth: ✅
- 날짜 제한 없이 취소 가능하며, 중단한 루틴이어도 허용한다. 완료 행을 삭제한다.
- 응답 `status`는 날짜와 무관하게 **`PENDING` 고정**이다. 그 날이 조회에서 어떻게 보이는지는 실행 기록 조회로 확인한다(#221):
  활성 루틴이면 스케줄에 따라 `PENDING`(오늘 · 미래 의무일) · `MISSED`(지난 의무일) · `UNRECORDED`(빈도형 지난 날)이거나
  행이 없다(지정형 비수행 요일). **중단한 루틴이면 파생하지 않으므로 그 날짜의 행이 사라진다**
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)
  카드 삭제 시 리액션도 CASCADE로 삭제하며, 실행 기록은 카드 삭제를 flush한 뒤 삭제한다.
  인증 사진은 카드의 `photo_object_key`를 확보한 뒤 커밋 후 삭제한다. 롤백 시 기존 사진은 유지한다.

- 성공 응답: `200`

---

#### `POST /api/v1/routine-executions/bulk-complete` — 날짜별 다중 완료
- Auth: ✅
- Content-Type: `application/json`
- 필드 · 오류 응답: Swagger UI의 `routine-service` 명세 · 스냅샷 [`docs/api/openapi/routine-service.json`](../api/openapi/routine-service.json)

```json
{"scheduledDate": "2026-09-13", "routineIds": [12, 34]}
```

- 사진·메모 없이 루틴마다 실행 1건과 카드 1장을 같은 트랜잭션으로 생성한다.
- 단건과 같은 소유권·수행 기간·스케줄·중단·중복 완료 검증을 적용한다. 한 건이라도 실패하면 전체 롤백.
  챌린지 루틴의 백필 창·`GetChallengeContext` 검증(#58)도 루틴마다 같다. 챌린지 확인은 저장 전에 챌린지 루틴마다 한 번씩 먼저 끝내고,
  하나라도 거부되면 아무것도 저장하지 않는다(한 요청 안의 챌린지 루틴은 모두 다른 챌린지라 결과를 재사용하지 않는다).
- ID는 중복 없는 양수 목록. 빈 목록은 200, `createdCount: 0`으로 정상 응답한다.
- ID 오름차순으로 처리·응답한다. 생성 수는 응답의 `createdCount`이며 스트릭 계산은 포함하지 않는다.

- 성공 응답: `200`
`executions`의 항목은 단건 완료 응답과 동일하다. 인증 모달·상세 달력의 백필·통계 다중 완료 모두 카드 생성 경로를 공유한다.

---

### 3-4. 통계

#### `GET /api/v1/statistics/me` — 개인 통계
- Auth: ✅
- Query: `period` (daily/weekly/monthly), `date` (기준 날짜, default: today)

**Response** `200`
```json
{
  "success": true,
  "message": "개인 통계가 조회되었습니다.",
  "data": {
    "period": "weekly",
    "baseDate": "2025-02-15",
    "totalScheduled": 14,
    "completedCount": 11,
    "achievementRate": 78.57,
    "currentStreak": 5,
    "longestStreak": 12,
    "dailySummaries": [
      {
        "date": "2025-02-09",
        "totalCount": 2,
        "completedCount": 2,
        "achievementRate": 100.0
      }
    ]
  }
}
```

---

#### `GET /api/v1/statistics/challenges/{challengeId}` — 챌린지 통계
- Auth: ✅

**Response** `200`
```json
{
  "success": true,
  "message": "챌린지 통계가 조회되었습니다.",
  "data": {
    "challengeId": 1,
    "groupAchievementRate": 81.5,
    "totalMembers": 8,
    "ranking": [
      {
        "rank": 1,
        "userId": 3,
        "nickname": "박열심",
        "achievementRate": 93.33,
        "completedCount": 28
      }
    ]
  }
}
```

---

### 3-5. 피드

#### `GET /api/v1/feed/challenges/{challengeId}` — 챌린지 피드 조회
- Auth: ✅
- Query: `page`, `size`, `sort` (latest/popular)

**Response** `200`
```json
{
  "success": true,
  "message": "피드가 조회되었습니다.",
  "data": {
    "content": [
      {
        "feedCardId": 55,
        "userId": 1,
        "nickname": "김루틴",
        "routineTitle": "아침 달리기",
        "photoUrl": "https://s3.../photo.jpg",
        "memo": "오늘도 완료!",
        "reactions": [
          { "emoji": "🔥", "count": 3, "reacted": false },
          { "emoji": "👏", "count": 1, "reacted": true }
        ],
        "createdAt": "2025-02-15T07:30:00Z"
      }
    ],
    "page": 0,
    "size": 20,
    "hasNext": true
  }
}
```

---

#### `POST /api/v1/feed/{feedCardId}/reactions` — 리액션 추가
- Auth: ✅

**Request**
```json
{
  "emoji": "🔥"
}
```

**Response** `201`
```json
{
  "success": true,
  "message": "리액션이 추가되었습니다.",
  "data": {
    "reactionId": 10,
    "feedCardId": 55,
    "emoji": "🔥"
  }
}
```

---

#### `DELETE /api/v1/feed/{feedCardId}/reactions/{reactionId}` — 리액션 취소
- Auth: ✅

**Response** `200`
```json
{
  "success": true,
  "message": "리액션이 취소되었습니다."
}
```

---

## 4. 채팅 (Chat Service)

### 4-1. 채팅방

#### `GET /api/v1/chat/rooms` — 내 채팅방 목록
- Auth: ✅

**Response** `200`
```json
{
  "success": true,
  "message": "채팅방 목록이 조회되었습니다.",
  "data": [
    {
      "roomId": 1,
      "roomType": "CHALLENGE",
      "name": "30일 아침 운동 챌린지",
      "lastMessage": {
        "content": "오늘도 모두 파이팅!",
        "sentAt": "2025-02-15T08:00:00Z"
      },
      "unreadCount": 3
    }
  ]
}
```

---

#### `GET /api/v1/chat/rooms/{roomId}` — 채팅방 상세
- Auth: ✅

**Response** `200`
```json
{
  "success": true,
  "message": "채팅방 정보가 조회되었습니다.",
  "data": {
    "roomId": 1,
    "roomType": "CHALLENGE",
    "name": "30일 아침 운동 챌린지",
    "memberCount": 5,
    "members": [
      {
        "userId": 1,
        "nickname": "김루틴",
        "role": "OWNER"
      }
    ]
  }
}
```

---

#### `GET /api/v1/chat/rooms/{roomId}/messages` — 메시지 조회 (커서 기반)
- Auth: ✅
- Query: `before` (messageId), `size` (default: 50)

**Response** `200`
```json
{
  "success": true,
  "message": "메시지 목록이 조회되었습니다.",
  "data": {
    "messages": [
      {
        "messageId": 200,
        "senderId": 2,
        "senderNickname": "이도전",
        "messageType": "TEXT",
        "content": "오늘 드디어 완료했어요!",
        "imageUrl": null,
        "isDeleted": false,
        "createdAt": "2025-02-15T07:45:00Z"
      }
    ],
    "hasMore": true,
    "oldestMessageId": 200
  }
}
```

---

#### `POST /api/v1/chat/rooms/{roomId}/read` — 읽음 처리
- Auth: ✅

**Request**
```json
{
  "lastReadMessageId": 200
}
```

**Response** `200`
```json
{
  "success": true,
  "message": "읽음 처리가 완료되었습니다."
}
```

---

### 4-2. WebSocket (STOMP)

```
연결: WS /ws/chat
헤더: Authorization: Bearer {accessToken}
```

**메시지 구독 (수신)**
```
SUBSCRIBE /topic/chat.room.{roomId}
```

수신 메시지:
```json
{
  "messageId": 201,
  "roomId": 1,
  "senderId": 1,
  "senderNickname": "김루틴",
  "messageType": "TEXT",
  "content": "파이팅!",
  "imageUrl": null,
  "createdAt": "2025-02-15T08:01:00Z"
}
```

**메시지 전송**
```
SEND /app/chat.send
```

```json
{
  "roomId": 1,
  "messageType": "TEXT",
  "content": "파이팅!",
  "imageUrl": null
}
```

---

## 5. 알림 (Notification Service)

### 5-1. 알림 히스토리

#### `GET /api/v1/notifications` — 알림 목록 조회
- Auth: ✅
- Query: `page`, `size`, `isRead` (true/false)

**Response** `200`
```json
{
  "success": true,
  "message": "알림 목록이 조회되었습니다.",
  "data": {
    "content": [
      {
        "notificationId": 1,
        "type": "ROUTINE_START",
        "title": "아침 달리기 시작 알림",
        "body": "오늘의 루틴을 시작할 시간입니다!",
        "isRead": false,
        "sentAt": "2025-02-15T06:55:00Z",
        "referenceType": "ROUTINE",
        "referenceId": 1
      }
    ],
    "page": 0,
    "size": 20,
    "hasNext": false
  }
}
```

---

#### `PATCH /api/v1/notifications/{notificationId}/read` — 알림 읽음 처리
- Auth: ✅

**Response** `200`
```json
{
  "success": true,
  "message": "알림이 읽음 처리되었습니다."
}
```

---

#### `POST /api/v1/notifications/read-all` — 전체 읽음 처리
- Auth: ✅

**Response** `200`
```json
{
  "success": true,
  "message": "모든 알림이 읽음 처리되었습니다."
}
```

---

### 5-2. 실시간 알림 (SSE)

#### `GET /api/v1/notifications/stream` — SSE 연결
- Auth: ✅
- 헤더: `Accept: text/event-stream`

수신 이벤트:
```
event: notification
data: {"notificationId":2,"type":"CHALLENGE_EVENT","title":"새 멤버가 참여했습니다.","body":"이도전님이 챌린지에 참여했습니다.","sentAt":"2025-02-15T09:00:00Z"}
```

---

### 5-3. 알림 설정

#### `GET /api/v1/notifications/settings` — 알림 설정 조회
- Auth: ✅

**Response** `200`
```json
{
  "success": true,
  "message": "알림 설정이 조회되었습니다.",
  "data": {
    "routineReminderEnabled": true,
    "challengeEventEnabled": true,
    "quietStartTime": null,
    "quietEndTime": null
  }
}
```

---

#### `PATCH /api/v1/notifications/settings` — 알림 설정 수정
- Auth: ✅

**Request**
```json
{
  "routineReminderEnabled": false,
  "challengeEventEnabled": true
}
```

**Response** `200`
```json
{
  "success": true,
  "message": "알림 설정이 변경되었습니다.",
  "data": {
    "routineReminderEnabled": false,
    "challengeEventEnabled": true
  }
}
```

---

## 부록 — 주요 Enum 값

| 필드 | 허용 값 |
|---|---|
| `users.role` | `USER`, `ADMIN` |
| `challenges.status` | `WAITING`, `ACTIVE`, `ENDED` |
| `challenge_members.role` | `LEADER`, `MEMBER` |
| `challenge_members.status` | `ACTIVE`, `LEFT`, `EXPELLED` |
| `routine_templates.schedule_type` | `DAILY`, `SPECIFIC_DAYS`, `WEEKLY_COUNT`, `MONTHLY_COUNT` (챌린지는 `SPECIFIC_DAYS` 불가) |
| `routine_templates.days_of_week` / `routines.preferred_days` | 요일 비트마스크 (bit0=월 … bit6=일). API는 `["MON","TUE","WED","THU","FRI","SAT","SUN"]` 배열로 표현 |
| `categories.code` / `routine_templates.category_code` / `challenges.category_code` | `EXERCISE`, `READING`, `STUDY`, `LANGUAGE`, `HEALTH`, `SLEEP`, `DIET`, `MEDITATION`, `SELF_IMPROVE`, `PRODUCTIVITY`, `HOBBY`, `QUIT_HABIT` |
| `routine_executions.status` | `PENDING`, `COMPLETED`, `MISSED` (저장 값은 `COMPLETED`뿐. 조회 응답에만 `UNRECORDED`가 더 있다 — #221) |
| `chat_rooms.room_type` | `CHALLENGE`, `DIRECT` |
| `chat_room_members.role` | `OWNER`, `MEMBER` |
| `chat_messages.message_type` | `TEXT`, `IMAGE`, `SYSTEM` |
| `notification_history.type` | `ROUTINE_START`, `DEADLINE`, `CHALLENGE_EVENT` |
| `notification_history.reference_type` | `CHALLENGE`, `ROUTINE`, `FEED_CARD`, `CHAT_ROOM` |
| `outbox.status` | `PENDING`, `PUBLISHED`, `FAILED` |
| `inbox.status` | `RECEIVED`, `PROCESSED`, `FAILED` |

---

## 부록 — errorCode 목록

> `common-core/.../exception/ErrorCode.java` 기준 (코드와 동기화 유지)

| errorCode | HTTP | 설명 |
|---|---|---|
| `VALIDATION_FAILED` | 400 | 유효성 검사 실패 |
| `BAD_REQUEST` | 400 | 요청 형식 오류 — 깨진 JSON · 타입 오류 · 필수 헤더 · 파라미터 · 파트 누락(#217) |
| `EXECUTION_BACKFILL_WINDOW_EXCEEDED` | 400 | 챌린지 루틴의 백필 창(오늘 + 지난 3일) 밖 날짜 인증(#58) |
| `EMPTY_FILE` | 400 | 빈 파일 · 파일 파트 누락 |
| `UNSUPPORTED_IMAGE_TYPE` | 400 | jpeg · png · webp가 아니거나 파일 시그니처 불일치 |
| `FILE_SIZE_EXCEEDED` | 400 | 파일 크기 초과(5MB) |
| `UNAUTHORIZED` | 401 | 토큰 없음 / 만료 |
| `INVALID_CREDENTIALS` | 401 | 이메일 또는 비밀번호 불일치 |
| `FORBIDDEN` | 403 | 권한 없음 |
| `NOT_CHALLENGE_MEMBER` | 403 | 챌린지 멤버가 아님 |
| `CHALLENGE_MEMBER_EXPELLED` | 403 | 강퇴된 사용자의 재참여 시도 |
| `CHAT_NOT_MEMBER` | 403 | 채팅방 멤버가 아님 |
| `USER_NOT_FOUND` | 404 | 사용자 없음 |
| `CHALLENGE_NOT_FOUND` | 404 | 챌린지 없음 |
| `ROUTINE_TEMPLATE_NOT_FOUND` | 404 | 루틴 템플릿 없음 |
| `ROUTINE_NOT_FOUND` | 404 | 루틴 없음 |
| `EXECUTION_NOT_FOUND` | 404 | 루틴 실행 기록 없음 |
| `CHAT_ROOM_NOT_FOUND` | 404 | 채팅방 없음 |
| `NOTIFICATION_NOT_FOUND` | 404 | 알림 없음 |
| `NOT_FOUND` | 404 | 없는 경로(#217) |
| `METHOD_NOT_ALLOWED` | 405 | 지원하지 않는 메서드(#217) |
| `NOT_ACCEPTABLE` | 406 | 요청한 응답 형식을 낼 수 없음(#217) |
| `EMAIL_ALREADY_EXISTS` | 409 | 이메일 중복 |
| `NICKNAME_ALREADY_EXISTS` | 409 | 닉네임 중복 |
| `NICKNAME_CHANGE_COOLDOWN_ACTIVE` | 409 | 닉네임 변경 30일 쿨다운 미경과 |
| `CHALLENGE_ALREADY_JOINED` | 409 | 이미 참여한 챌린지 |
| `CHALLENGE_FULL` | 409 | 챌린지 인원 초과 |
| `CHALLENGE_ALREADY_ENDED` | 409 | 이미 종료된 챌린지 |
| `CHALLENGE_ALREADY_ACTIVE` | 409 | 이미 시작된 챌린지 — MVP에서 WAITING 상태가 아닌 챌린지 참여 시도 시 |
| `CHALLENGE_NOT_STARTED` | 409 | 아직 시작되지 않은 챌린지 |
| `EXECUTION_ALREADY_COMPLETED` | 409 | 이미 완료된 수행 기록 |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | 지원하지 않는 요청 형식(#217) |
| `TOO_MANY_REQUESTS` | 429 | Rate Limit 초과 |
| `INTERNAL_SERVER_ERROR` | 500 | 서버 내부 오류 |
| `FILE_UPLOAD_FAILED` | 500 | 파일 읽기 · 저장소 업로드 실패 |
| `FILE_DELETE_FAILED` | 500 | 저장소 삭제 실패 — 지금 REST 경로는 삭제 실패를 삼켜 응답으로 나가지 않는다 |
| `SERVICE_UNAVAILABLE` | 503 | 일시적 서버 문제 (Circuit Breaker 등) |
| `INVALID_EVENT_MESSAGE` | — | **REST 응답에 쓰이지 않는다.** Kafka 리스너가 Inbox에 저장할 수 없는 메시지(깨진 JSON · `eventId` 누락)에 던지고, 컨슈머 에러 핸들러가 재시도 없이 DLT로 보낸다(#235) |
