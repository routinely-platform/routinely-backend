# gRPC 명세 (gRPC Service Specification)

> 서비스 간 동기 통신은 gRPC를 사용한다.
> "지금 당장 결과가 필요한 요청"에만 사용하며, 이벤트성 통신은 Kafka를 사용한다. (ADR-0007)

---

## 기본 원칙

- **Command는 gRPC** — 즉시 결과가 필요한 내부 서비스 간 요청
- **단방향 의존** — 호출 방향은 항상 소비자 → 제공자. 순환 호출 금지
- **Proto 파일 위치** — `libs/proto/src/main/proto/` 에 중앙 관리
- **서버 reflection은 `local`에서만 켠다** — 서비스·메서드·메시지 구조가 드러나므로 기본은 끈다(`spring.grpc.server.reflection.enabled`, #199)

---

## 호출 관계 요약

```
NotificationService ──────→ RoutineService
                            (CheckNotificationDue — 신설 예정, ADR-0045)

RoutineService ────────────→ ChallengeService
                            (GetChallengeContext)

ChallengeService ──────────→ RoutineService
                            (ListCategories — Redis 캐싱)

ChallengeService ──────────→ UserService
                            (GetUsers — 캐시 없음)
```

| Caller | Server | RPC | 호출 시점 |
|--------|--------|-----|-----------|
| NotificationService | RoutineService | `CheckNotificationDue` | **알림 발송 직전 판정** — 빈도형 목표 달성 · 마감 대상 여부 (ADR-0045, 신설 예정) |
| RoutineService | ChallengeService | `GetChallengeContext` | 챌린지 루틴 실행 완료 처리 전 유효성 검증 |
| ChallengeService | RoutineService | `ListCategories` | 챌린지 생성 시 categoryCode 유효성 검증 (Redis TTL 24h 캐싱) |
| ChallengeService | UserService | `GetUsers` | 랭킹 · 멤버 목록 응답에 닉네임 · 이미지를 붙일 때 (요청마다 배치 1회, #153) |

> **ChatService는 멤버 판정에 gRPC를 쓰지 않는다**(2026-09-13, ADR-0046) — 이벤트로 동기화한 로컬 `chat_room_members`로 한다.
> 발신자 닉네임은 user-service `GetUsers`(#153)를 부른다(채팅 쪽 호출은 미구현) — 챌린지 서비스에 묻는 호출은 없다.
>
> `CheckNotificationDue` 판정에는 **지정형 리마인더도 포함된다** — 그날 이미 했으면 보내지 않는다(`policies.md` §8, 2026-09-13).

---

## Proto 정의

### `routine_service.proto`

RoutineService가 gRPC 서버로 동작한다.

```protobuf
syntax = "proto3";

package routinely.routine.v1;

option java_multiple_files = true;
option java_package = "com.routinely.proto.routine";
option java_outer_classname = "RoutineServiceProto";

service RoutineGrpcService {
  // ChallengeService → RoutineService
  // 카테고리 목록 조회 (challenge-service Redis 캐싱 — TTL 24h)
  rpc ListCategories(ListCategoriesRequest) returns (ListCategoriesResponse);
}

message ListCategoriesRequest {}

message CategoryItem {
  string code          = 1;
  string name          = 2;
  string icon          = 3;
  int32  display_order = 4;
}

message ListCategoriesResponse {
  repeated CategoryItem categories = 1;
}
```

---

### `challenge_service.proto`

ChallengeService가 gRPC 서버로 동작한다.

```protobuf
syntax = "proto3";

package routinely.challenge.v1;

option java_multiple_files = true;
option java_package = "com.routinely.proto.challenge";
option java_outer_classname = "ChallengeServiceProto";

enum ChallengeLifecycleStatus {
  CHALLENGE_LIFECYCLE_STATUS_UNSPECIFIED = 0;
  WAITING = 1;
  ACTIVE  = 2;
  ENDED   = 3;
}

service ChallengeGrpcService {
  // ChatService → ChallengeService
  // 채팅방 입장 또는 메시지 발송 전 챌린지 멤버 여부 확인
  rpc CheckMembership(CheckMembershipRequest) returns (CheckMembershipResponse);

  // RoutineService → ChallengeService
  // 챌린지 루틴 실행 완료 처리 전 챌린지 유효성 및 멤버 상태 확인
  rpc GetChallengeContext(GetChallengeContextRequest) returns (GetChallengeContextResponse);
}

// ── CheckMembership ────────────────────────────────────────────────

message CheckMembershipRequest {
  int64 challenge_id = 1;
  int64 user_id      = 2;
}

message CheckMembershipResponse {
  bool   is_active_member = 1; // ACTIVE 상태 멤버 여부
  string member_role      = 2; // "LEADER" | "MEMBER" — is_active_member=false 이면 빈 문자열
}

// ── GetChallengeContext ────────────────────────────────────────────

message GetChallengeContextRequest {
  int64 challenge_id = 1; // routine_templates.challenge_id (RoutineService가 직접 전달)
  int64 user_id      = 2;
}

message GetChallengeContextResponse {
  ChallengeLifecycleStatus challenge_status = 1;
  bool                     is_member_active = 2; // 해당 사용자가 ACTIVE 멤버인지
}
```

---

### `user_service.proto`

UserService가 gRPC 서버로 동작한다.

```protobuf
syntax = "proto3";

package routinely.user.v1;

option java_multiple_files = true;
option java_package = "com.routinely.proto.user";
option java_outer_classname = "UserServiceProto";

// 사용자 조회 결과의 상태. RPC 실패는 여기 담지 않고 gRPC Status로 나간다.
enum UserStatus {
  USER_STATUS_UNSPECIFIED = 0;
  ACTIVE    = 1; // 활성 사용자
  WITHDRAWN = 2; // 탈퇴한 사용자 — 닉네임 · 이미지를 싣지 않는다
  NOT_FOUND = 3; // user-service에 없는 ID — 호출한 쪽 데이터 이상
}

service UserGrpcService {
  // ChallengeService → UserService
  // 여러 사용자의 닉네임 · 프로필 이미지를 한 번에 조회한다.
  //
  // - 빈 목록: OK + 빈 응답
  // - 중복 ID: 제거하고 한 번만 돌려준다
  // - 0 이하 ID: INVALID_ARGUMENT (요청 전체 거절)
  // - 상한: 중복 제거 후 100명. 넘으면 INVALID_ARGUMENT — 호출하는 쪽이 나눠 부른다
  // - 순서: 보장하지 않는다. user_id로 찾는다
  // - 요청한 ID는 (중복 제거 후) 빠짐없이 한 항목씩 돌려준다
  rpc GetUsers(GetUsersRequest) returns (GetUsersResponse);
}

// ── GetUsers ───────────────────────────────────────────────────────
message GetUsersRequest {
  repeated int64 user_ids = 1;
}

message UserSummary {
  int64           user_id           = 1;
  UserStatus      status            = 2;
  optional string nickname          = 3; // ACTIVE일 때만 있다
  optional string profile_image_url = 4; // ACTIVE이고 이미지를 등록했을 때만 있다
}

message GetUsersResponse {
  repeated UserSummary users = 1;
}
```

---

## RPC 상세

### `ListCategories`

**호출자**: ChallengeService

**호출 시점**:
- 챌린지 생성 시 요청된 `categoryCode` 유효성 검증

**처리 흐름**:

```
ChallengeService (챌린지 생성 요청 수신)
    └── Redis 캐시 확인
        ├── HIT  → 캐시된 카테고리 목록으로 검증
        └── MISS → RoutineGrpcService.ListCategories({})
                   └── Redis SET (TTL 24h) → 검증 수행
```

> Redis 키: `categories:active` — 카테고리는 정적 데이터이므로 TTL을 길게 설정한다.

---

### `CheckMembership`

**호출자**: ~~ChatService~~ — **2026-09-13 ADR-0046으로 채팅은 호출하지 않는다.**
현재 호출자는 없다(서버만 존재). 챌린지 루틴 완료 시 멤버십 검증에 쓸지는 **#58**에서 정한다.

**처리 흐름**:

```
호출자
    └── ChallengeGrpcService.CheckMembership(challengeId, userId)
        └── is_active_member == true
            ├── true  → 처리 계속
            └── false → FORBIDDEN (NOT_CHALLENGE_MEMBER)
```

**응답 케이스**:

| 상황 | `is_active_member` | `member_role` |
|------|--------------------|---------------|
| ACTIVE 멤버 (일반) | true | `MEMBER` |
| ACTIVE 멤버 (리더) | true | `LEADER` |
| 탈퇴/추방 멤버 | false | `""` |
| 멤버 아님 | false | `""` |

---

### `GetChallengeContext`

**호출자**: RoutineService

**호출 시점**:
- 사용자가 챌린지 루틴 실행을 COMPLETED로 처리하려 할 때

> 챌린지 소속 여부는 RoutineService가 `routine_templates.challenge_id` 보유 여부로 직접 판단한다.
> `challenge_id`가 있는 루틴에 대해서만 본 RPC를 호출하며, `challenge_id`를 그대로 전달한다.
> (routine_templates는 routine-service 소유이므로 ChallengeService는 routineTemplateId를 해석할 수 없다.)

**처리 흐름**:

```
RoutineService (루틴 실행 완료 요청 수신)
    ├── routine_templates 조회 → challenge_id 확인
    │   ├── challenge_id IS NULL → 개인 루틴으로 처리 (gRPC 호출 불필요)
    │   └── challenge_id IS NOT NULL → 챌린지 루틴
    │       └── ChallengeGrpcService.GetChallengeContext(challengeId, userId)
    │           ├── WAITING                   → 409 CHALLENGE_NOT_STARTED
    │           ├── ENDED                     → 409 CHALLENGE_ALREADY_ENDED
    │           ├── is_member_active == false → 403 NOT_CHALLENGE_MEMBER
    │           ├── NOT_FOUND                 → 404 CHALLENGE_NOT_FOUND (+ log.error, 데이터 이상)
    │           └── 모두 통과 → 실행 완료 처리
```

**호출 측 구현** (#58 ✅) — `routine-service` `infrastructure/grpc/ChallengeServiceGrpcClient`

- deadline 3s + 서킷 브레이커 `challenge-service-cb`(COUNT_BASED 10 · 최소 5 · 실패율 50% · OPEN 10s · timelimiter 5s)
- **Fail Closed** — 호출 실패·서킷 OPEN이면 `503 SERVICE_UNAVAILABLE`로 인증을 막는다
- **`NOT_FOUND`는 장애로 세지 않는다** — supplier 안에서 잡아 "없음" 결과로 바꾼다. 밖으로 던지면 서킷이 실패로 세어 503이 된다
- `challenge_status`가 `UNSPECIFIED`/모르는 값이면 판단 근거가 없으므로 장애로 보고 막는다
- 호출 위치는 **트랜잭션 밖 파사드** `RoutineExecutionCompletionService`다 — 루틴을 잠금 없이 읽어 챌린지 루틴이면 확인하고,
  통과해야 `@Transactional` 서비스(잠금 → 미래·활성·종료일·기간·백필 창·요일·중복 → 업로드 → 저장 → Outbox)로 넘긴다.
  챌린지 생성의 `ChallengeCreationService`와 같은 구조로, 원격 응답을 기다리는 동안 DB 커넥션·루틴 잠금을 쥐지 않는다
- 원격 확인이 로컬 검증보다 앞이라 챌린지 루틴에서는 **챌린지 상태 오류가 먼저** 난다(종료 후 날짜 → `ENDED`, 장애 중이면 창 밖 날짜도 503).
  확인과 잠금 사이에 탈퇴하면 그 한 건은 통과한다 — 트랜잭션 밖으로 뺀 대가로 받아들인다
- 일괄 완료는 파사드가 챌린지 루틴마다 한 번씩 확인하고, 하나라도 거부되면 서비스를 부르지 않는다
- 완료 취소에는 호출하지 않는다

**응답 케이스**:

> RoutineService는 `routine_templates.challenge_id IS NOT NULL`인 경우에만 이 RPC를 호출한다.

| 상황 | `challenge_status` | `is_member_active` |
|------|--------------------|--------------------|
| ACTIVE 챌린지 / ACTIVE 멤버 | `ACTIVE` | true |
| 종료된 챌린지 | `ENDED` | - |
| 시작 전 챌린지 | `WAITING` | - |
| ACTIVE 챌린지 / 탈퇴한 멤버 | `ACTIVE` | false |
| 챌린지 없음 | gRPC Status `NOT_FOUND` | - |

---

### `GetUsers`

**호출자**: ChallengeService (#153). 피드 작성자(#59) · 채팅 발신자(#72 · #73)도 이 RPC를 쓸 예정이다.

**계약**

| 입력 | 결과 |
|---|---|
| 빈 목록 | `OK` + 빈 응답 |
| 중복 ID | 제거하고 한 번만 돌려준다 |
| 0 이하 ID가 하나라도 있음 | `INVALID_ARGUMENT` — 요청 전체 거절 |
| 중복 제거 후 100명 초과 | `INVALID_ARGUMENT` — 호출하는 쪽이 나눠 부른다 |

- 응답 순서는 보장하지 않는다. `user_id`로 찾는다
- 요청한 ID는 (중복 제거 후) 빠짐없이 한 항목씩 돌아온다

| 사용자 | `status` | `nickname` | `profile_image_url` |
|---|---|---|---|
| 활성 | `ACTIVE` | 있음 | 등록했으면 있음, 아니면 필드 없음 |
| 탈퇴 | `WITHDRAWN` | 필드 없음 | 필드 없음 |
| 없는 ID | `NOT_FOUND` | 필드 없음 | 필드 없음 |

> 탈퇴는 정상이고 없는 ID는 호출한 쪽의 데이터 이상이라 나눈다. 화면 문구("탈퇴한 사용자")는 서버가 채우지 않는다.

**호출 측 구현** — `challenge-service` `infrastructure/grpc/UserServiceGrpcClient`

- deadline **1s** + 서킷 브레이커 `user-service-cb`(COUNT_BASED 10 · 최소 5 · 실패율 50% · OPEN 10s · timelimiter 5s). 재시도 없음.
  게이트웨이의 challenge-service 한도가 3초라 DB · Redis 조회 몫을 남긴다
- **캐시 없음** — 최대 정원 20명을 기본 키로 한 번에 읽어 비용이 작고, 캐시는 옛 이름 · 탈퇴 반영 지연을 만든다.
  부하 테스트에서 이름 조회가 병목으로 측정되면 다시 본다
- **Fail Open** — 호출 실패 · 서킷 OPEN이면 그 응답의 이름이 전부 비고(`nickname: null`, `withdrawn: false`) 본문은 `200`이다.
  정합성이 걸린 `GetChallengeContext`(Fail Closed)와 반대다. 실패를 탈퇴로 표시하지 않는다
- `NOT_FOUND`는 경고 로그를 남기고 이름만 비운다
- 호출 위치는 **트랜잭션 밖 파사드** `ChallengeProfileQueryService`(`Propagation.NEVER`)다
- 채널 주소: `USER_SERVICE_HOST` · `USER_SERVICE_GRPC_PORT`(기본 9081)

---

## 오류 처리

gRPC 호출 실패 시 gRPC Status Code를 사용한다.

| 상황 | gRPC Status | 호출자 처리 |
|------|-------------|-------------|
| 정상 | `OK` | 응답 값으로 비즈니스 로직 처리 |
| 챌린지 없음 | `NOT_FOUND` | HTTP 404 반환 (서킷 실패로 세지 않는다) |
| 내부 오류 | `INTERNAL` | `GetChallengeContext`: HTTP 503 (Fail Closed, 서킷 실패로 센다) |
| 타임아웃 | `DEADLINE_EXCEEDED` | HTTP 503 (Fail Closed, 서킷 실패로 센다) |
| `GetUsers` 잘못된 요청 | `INVALID_ARGUMENT` | 이름 없이 HTTP 200 (Fail Open) |
| `GetUsers` 내부 오류 · 타임아웃 · 연결 실패 | `INTERNAL` · `DEADLINE_EXCEEDED` · `UNAVAILABLE` | 이름 없이 HTTP 200 (Fail Open, 서킷 실패로 센다) |

> 비즈니스 판단(멤버 아님, 챌린지 종료 등)은 gRPC Status가 아닌
> 응답 필드(`is_active_member`, `challenge_status`)로 전달한다.

---

## 포트 설정

| 서비스 | HTTP 포트 | gRPC 포트 |
|--------|-----------|-----------|
| user-service | 8081 | 9081 |
| routine-service | 8082 | 9082 |
| challenge-service | 8083 | 9083 |
| chat-service | 8084 | 9084 |
| notification-service | 8085 | 9085 |

gRPC 포트는 HTTP 포트 + 1000으로 통일한다. 모두 내부 통신 전용이며 외부 포트나 게이트웨이 라우트로 열지 않는다(ADR-0019).
