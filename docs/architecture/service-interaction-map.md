# 서비스 상호작용 지도 — Kafka 이벤트 · gRPC

> **이 문서는 그림이 본문이다.** REST API는 OpenAPI 명세(local 게이트웨이 `/swagger-ui.html` · 스냅샷 `docs/api/openapi/`, #201)가 담당하지만 **이벤트와 gRPC는 코드를 다 열어보기
> 전에는 전경이 보이지 않는다.** 여기서 "누가 무엇을 발행하고 누가 받는가"를 한 장으로 본다.
>
> **최종 갱신**: 2026-12-09 · **기준**: #235 수신 실패 DLT 격리
>
> 상세 페이로드는 `docs/requirements/event-spec.md` · `grpc-spec.md`를 본다. 이 문서는 **관계와 상태**만 담는다.

## 범례

| 표기 | 뜻 |
|---|---|
| ✅ | 발행·소비 양단이 구현되어 동작한다 |
| 🟡 | 한쪽만 있다 (발행만 / 소비자만) |
| ⬜ | 양쪽 다 없다 |
| 🆕 | 규약 정리(2026-08-23)로 **신설이 결정된 것** |

---

## 1. 전체 지도

```mermaid
graph LR
  subgraph U["user-service"]
    U1[" "]
  end
  subgraph C["challenge-service"]
    C1[" "]
  end
  subgraph R["routine-service"]
    R1[" "]
  end
  subgraph N["notification-service<br/>(껍데기)"]
    N1[" "]
  end
  subgraph H["chat-service<br/>(껍데기)"]
    H1[" "]
  end
  DLT[("{토픽}-dlt<br/>구독자 없음 · 수동 재투입")]

  C -- "challenge.started(정의·멤버 포함) ✅" --> R
  C -- "challenge.started 🟡" --> N
  C -- "challenge.started 🟡" --> H
  C -- "challenge.ended ⬜" --> N
  C -- "challenge.ended ⬜" --> H
  C -- "challenge.member.joined 🟡" --> C
  C -- "challenge.member.joined ⬜🆕" --> R
  C -- "challenge.member.left(challengeStatus) ✅ #158" --> R
  C -- "challenge.member.left ✅ #158" --> C
  C -- "challenge.member.left ⬜" --> H
  C -- "challenge.member.left ⬜🆕" --> N
  R -- "routine.execution.completed ✅" --> C
  R -- "routine.execution.cancelled ✅" --> C
  R -- "routine.notification.scheduled 🟡" --> N
  H -- "chat.message.created ⬜" --> H

  R -. "수신 실패 격리 ✅ #235 · #158<br/>challenge.started · member.left -dlt" .-> DLT
  C -. "수신 실패 격리 ✅ #235 · #158<br/>member.joined · member.left · execution.completed · cancelled -dlt" .-> DLT

  C -. "gRPC ListCategories ✅" .-> R
  R -. "gRPC CheckMembership 🟡" .-> C
  R -. "gRPC GetChallengeContext ✅" .-> C
  C -. "gRPC GetUsers ✅ #153" .-> U

  classDef shell fill:#f5f4ef,stroke:#b8b3a6,stroke-dasharray:4 3
  classDef dlt fill:#fdecea,stroke:#c0392b
  class N,H shell
  class DLT dlt
```

**점선은 gRPC(동기), 실선은 Kafka(비동기)다.** 회색 점선 박스는 아직 껍데기인 서비스다.
**붉은 원통(`{토픽}-dlt`)으로 가는 점선**은 예외다 — 도메인 이벤트가 아니라 Inbox에 저장하지 못한 수신 메시지를 컨슈머
에러 핸들러가 직접(Outbox 없이) 옮기는 격리 경로다(#235).

---

## 2. Kafka 토픽

### 발행·구독 매트릭스

| 토픽 | Publisher | Subscriber | 파티션 키 | 상태 |
|---|---|---|---|:---:|
| ~~`challenge.created`~~ | ~~Challenge~~ | ~~Routine~~ | — | ⛔ **제거** — 발행·소비 코드 삭제 (ADR-0044 · #167) |
| `challenge.started` | Challenge | Routine · Notification · Chat | `challengeId` | 🟡 Routine ✅ — 멤버별 루틴 생성(#157) · Notification · Chat ⬜. 페이로드에 루틴 정의 · `members` · `leaderUserId`(#167) |
| `challenge.ended` | Challenge | Notification · Chat | `challengeId` | ⬜ **미발행** — 코드는 전이만 한다 · 페이로드에 `members` 추가 🆕 |
| `challenge.member.joined` | Challenge | **Challenge**(랭킹) · 🔵 v2: Routine · Chat (#118) | `challengeId` | 🟡 부분 |
| `challenge.member.left` | Challenge | Chat · **Routine** · **Challenge**(랭킹 제외) · **Notification**(방장 승계) 🆕 | `challengeId` | 🟡 Routine ✅ — 챌린지 루틴 비활성화 · 랭킹 ✅ — ZREM(#158) · Chat · Notification ⬜. 페이로드에 `challengeStatus`(탈퇴 시점 상태, #158) · `newLeaderUserId` · `challengeName`(#159) ✅ |
| ~~`challenge.deleted`~~ | ~~Challenge~~ | ~~Routine~~ | — | ⛔ **철회** (ADR-0042 개정 · ADR-0044) |
| `routine.execution.completed` | Routine | Challenge | `userId` | ✅ |
| **`routine.execution.cancelled`** | Routine | Challenge | `userId` | ✅ |
| `routine.notification.scheduled` | Routine | Notification | `userId` | 🟡 발행 구현 — 챌린지 루틴 생성(#157) · 탈퇴 비활성화 `active=false`(#158)까지 배선 · Notification 소비 ⬜ |
| `chat.message.created` | Chat | Chat (전 인스턴스 — **인스턴스마다 다른 그룹**) | `roomId` | ⬜ |
| `challenge.started-dlt` · `challenge.member.left-dlt` | Routine (에러 핸들러 직접 발행) | 없음 — 수동 재투입 | 원래 키 | ✅ #235 · #158 |
| `challenge.member.joined-dlt` · `challenge.member.left-dlt` · `routine.execution.completed-dlt` · `routine.execution.cancelled-dlt` | Challenge (에러 핸들러 직접 발행) | 없음 — 수동 재투입 | 원래 키 | ✅ #235 · #158 |

> **모든 발행은 Outbox를 거친다**(ADR-0012). 소비는 Inbox에 적재 후 스케줄러가 처리한다(ADR-0014).
> **수신 실패 — `{토픽}-dlt`**: Inbox에 저장하지 못한 메시지는 백오프 재시도 뒤 원래 토픽 이름에 `-dlt`를 붙인 토픽으로 격리한다.
> 구독자는 없다(수동 재투입). 발행은 컨슈머 에러 핸들러가 직접 한다 — Outbox 규칙의 유일한 예외(#235 · ADR-0012 · ADR-0014 개정).
> **예외 — `chat.message.created`** 는 Inbox를 쓰지 않는다. 공유 Inbox가 다른 인스턴스의 수신을 중복으로 막아 브로드캐스트가 깨진다(ADR-0016 보완 · 2026-09-13).

### 신설·변경 사항

#61: completed의 routineTemplateId를 routineId로 교체하고 acceptedCount/reachedAt/revision 스냅샷을 추가했다.
completed/cancelled는 같은 스냅샷 계약이며 개인 이벤트는 랭킹 필드를 생략한다.
`routine.notification.scheduled`도 같은 시퀀스의 `revision`을 싣는다 — 소비자가 옛 스냅샷을 거르는 기준이다.
#183: `challenge.member.joined`는 챌린지 생성 시 **방장 참여(`role: LEADER`)로도 발행**된다 — 방장도 같은 경로로 0회 랭킹 행을 받는다.
#167: 챌린지가 루틴 정의를 소유하면서 `challenge.created`를 없애고, 정의는 `challenge.started`로 시작 시점에 한 번 보낸다.

| | 무엇 | 왜 |
|---|---|---|
| ✅ #61 | **`routine.execution.cancelled`** | 완료 이벤트만 있어 **랭킹이 오르는 경로만 있고 내려가는 경로가 없었다.** 캡 때문에 단순 감소는 틀린다 — **재계산은 routine-service가 한다.** 누적 인정 횟수를 싣고 소비 측은 `revision`을 비교해 덮어쓴다(S33 · 2026-09-10) |
| ⛔ #167 | ~~`challenge.created`~~ | **발행·소비 제거.** 챌린지 템플릿을 만들 이유가 사라졌다(ADR-0044). routine-service의 소비 토픽은 0개가 된다 — Inbox `eventType` 라우팅은 #157/#158에서 넣는다 |
| ✅ #157 | `challenge.started` **소비** | routine-service가 멤버마다 챌린지 루틴을 만든다. 정의는 페이로드에서 복사(추가 조회 없음). Inbox는 `InboxEventHandler` 목록을 `eventType` 키로 라우팅 — #158 `challenge.member.left`가 두 번째 처리기. 한 사용자 = 챌린지당 루틴 1개(`uq_routines_challenge_user`, V8) |
| 🔧 #167 | `challenge.started` **페이로드** | 루틴 정의 5개(`routineTitle` · `categoryCode` · `scheduleType` · `daysOfWeek` · `targetCount`) + `members[{userId, joinedAt}]`(시작 시점 `ACTIVE`) + `leaderUserId` — 소비자가 추가 RPC 없이 루틴·채팅방을 만든다 |
| ⛔ | ~~`challenge.deleted`~~ | **2026-09-13 철회.** 정리할 챌린지 템플릿이 ADR-0044로 사라졌고, `WAITING` 챌린지는 다른 서비스에 남기는 것이 없다 |
| ✅ #159 | `challenge.member.left` **페이로드** | **`newLeaderUserId`(승계 없으면 `null`) · `challengeName`(탈퇴 당시 제목) 추가** — 승계당한 사람이 자기가 방장이 된 걸 알 방법이 없었고, 알림(#68)은 챌린지 정보를 갖지 않는다. 옛 메시지에는 두 키가 없다 — 두 소비자 모두 없음 · `null` · 값을 같은 규칙으로 처리한다(지금은 쓰지 않는다). **시작 전 빈 챌린지 하드 삭제는 `left`를 내지 않는다** |
| ✅ #159 | 랭킹 처리기 — **삭제된 챌린지의 늦은 이벤트** | 멤버도 챌린지도 없으면 `PROCESSED`(할 일 없음), 챌린지는 있는데 멤버만 없으면 지금처럼 실패. `joined` · `left` · `completed` · `cancelled` 공통 |
| ✅ #158 | `challenge.member.left` **구독자** | **Routine 추가**(챌린지 루틴 비활성화 + `active=false` 알림 예약) · **Challenge 추가**(랭킹 제외 + ZSET `ZREM`, summary 유지). 랭킹은 멤버 잠금 + 현재 상태로 joined/left 순서 역전을 흡수한다 — 멤버 버전은 v2(#118) |
| ✅ #158 | `challenge.member.left` **페이로드** | **`challengeStatus` 추가** — 락 직후 · 탈퇴 처리 전 상태. routine-service가 "시작 전 탈퇴인가"를 판정한다: `WAITING`이면 루틴이 있어도 no-op(재참여 멤버십의 루틴), 그 밖에 루틴이 없으면 `challenge.started` 미처리로 보고 재시도 |
| ✅ #158 | `challenge.member.joined` **랭킹 처리** | summary가 있으면 0으로 되돌리지 않고 **기존 점수로 ZSET 복원**(재참여) |
| 🔧 | `challenge.member.joined` **구독자** | **Routine 추가**(v2 — `ACTIVE` 재참여 시 루틴 인스턴스 복원) |
| 🔧 | `challenge.member.joined` **구독자** | **Notification 제거** — 참여 알림은 없다(`policies.md` §8). **Chat은 v2로** — MVP에서는 방이 생기기 전에만 참여가 일어난다 (2026-09-13) |
| 🔧 | `challenge.member.left` **구독자** | **Notification 추가** — `newLeaderUserId`가 있으면 새 방장에게 `CHALLENGE_EVENT` (2026-09-13) |
| ✅ #235 | **`{토픽}-dlt`** (routine · challenge가 소비하는 토픽 전부) | Inbox 저장 실패가 기본 에러 핸들러에서 **로그만 남고 유실**됐다. 백오프 6회 뒤, 형식 오류는 즉시 원문을 DLT로 옮기고 그 뒤에만 오프셋을 넘긴다 |
| 🔧 | `routine.execution.completed` **구독자** | **Notification 제거** — 보낼지는 발송 직전 gRPC `CheckNotificationDue`로 묻는다 (ADR-0045) |

---

## 3. gRPC 호출 관계

```mermaid
graph LR
  C["challenge-service<br/>:9083"]
  R["routine-service<br/>:9082"]
  U["user-service<br/>:9081"]
  N["notification-service<br/>:9085"]

  C -->|"ListCategories ✅"| R
  R -->|"CheckMembership 🟡"| C
  R -->|"GetChallengeContext ✅"| C
  C -->|"GetUsers ✅"| U
  N -->|"CheckNotificationDue ⬜🆕"| R
```

| 호출 | 방향 | 용도 | 상태 |
|---|---|---|:---:|
| `ListCategories` | Challenge → Routine | 챌린지 생성 시 카테고리 코드 검증 (Redis 캐시 TTL 24h) | ✅ |
| `CheckMembership` | Routine → Challenge | 멤버십 검증 — #58은 `GetChallengeContext`가 멤버 활성 여부까지 돌려줘 쓰지 않는다 | 🟡 서버만 |
| `GetChallengeContext` | Routine → Challenge | 챌린지 루틴 완료 전 챌린지 상태·멤버 활성 확인. Fail Closed, `NOT_FOUND`는 서킷 실패로 세지 않음 (#58) | ✅ |
| `GetUsers` | Challenge → User | 랭킹·멤버 목록의 닉네임 · 이미지 채우기. 요청마다 배치 1회(캐시 없음), Fail Open — 실패하면 이름만 비고 200 (#153) | ✅ |
| **`CheckNotificationDue`** 🆕 | Notification → Routine | **발송 직전 판정** — 빈도형 목표 달성 · 마감 대상 여부. 사용자 단위 배치 (ADR-0045, #69) | ⬜ |

> **트랜잭션 경계와 원격 호출** — 원칙은 트랜잭션 밖에서 부르는 것이다(`tech-story.md` "트랜잭션 경계와 원격 호출 분리").
> `GetChallengeContext`(#58)도 챌린지 생성의 `ChallengeCreationService`와 같이 **트랜잭션 밖 파사드**
> (`RoutineExecutionCompletionService`)에서 부르고, 통과하면 `@Transactional` 서비스가 잠금 뒤 로컬 검증·저장을 한다.
> 근거는 `grpc-spec.md` §`GetChallengeContext`.
> `GetUsers`(#153)는 반대 순서다 — 읽기 트랜잭션을 먼저 끝내고 `ChallengeProfileQueryService`가 밖에서 이름을 붙인다.

---

## 4. 시나리오 시퀀스

### 4-1. 챌린지 생성 → 시작 → 인증 → 랭킹

```mermaid
sequenceDiagram
  actor L as 방장
  participant C as challenge-service
  participant R as routine-service
  participant Rd as Redis ZSET

  L->>C: POST /challenges
  C->>R: gRPC ListCategories ✅
  R-->>C: 카테고리 코드 목록
  Note over C: 트랜잭션 — challenges INSERT(루틴 정의 포함) + 방장 joined Outbox
  Note over C: challenge.created는 없다 (ADR-0044 · #167)<br/>챌린지 템플릿을 만들지 않는다

  Note over C: 매일 00:00 KST 스케줄러 (ShedLock)
  C-->>R: challenge.started(정의 · members · leaderUserId) ✅ #157
  Note over R: 리스너 — 원문을 routine_inbox에 저장 후 ACK<br/>스케줄러 → eventType 라우팅 → ChallengeStartedHandler
  Note over R: 한 트랜잭션 — 멤버별 routines INSERT(정의 복사 · ended_at 필수)<br/>+ 멤버별 routine.notification.scheduled Outbox + Inbox PROCESSED

  actor M as 멤버
  M->>R: POST /routines/{id}/executions/{date}/complete
  Note over R: COMPLETED 행 + feed_cards + Outbox INSERT<br/>execDate 기준 캡 계산
  R-->>C: routine.execution.completed ✅
  Note over C: revision 비교 → summary 갱신<br/>활성 멤버만 ZADD
  C->>Rd: ZADD score=acceptedCount

  M->>R: DELETE .../complete
  Note over R: feed_reactions → feed_cards → executions
  Note over R: 삭제 flush 후 캡 재계산 + Outbox
  R-->>C: routine.execution.cancelled ✅
  Note over C: revision 비교 → summary 갱신
  C->>Rd: ZADD (갱신)
```

### 4-1-1. 수신 실패 — Inbox 저장이 안 될 때 (#235)

리스너가 Inbox에 저장하지 못하면 오프셋을 넘기기 전에 원문을 DLT로 옮긴다. 아래는 4-1의 `routine.execution.completed`
수신을 예로 들지만, routine · challenge가 소비하는 토픽 전부가 같은 에러 핸들러를 쓴다.

```mermaid
sequenceDiagram
  participant K as Kafka (원래 토픽)
  participant L as 리스너 (Inbox 저장)
  participant E as 에러 핸들러
  participant D as 토픽-dlt

  K->>L: 레코드 (offset n)
  alt 일시 장애가 재시도 중에 풀림
    L--xE: 원래 예외 — DB 연결 · 타임아웃
    Note over E,L: 1s → 2s → … 다시 시도 (컨슈머 스레드가 잠든다)
    L->>K: 저장 성공 → offset n+1 커밋 — DLT 없음
  else 격리 — 형식 오류(재시도 0회) 또는 일시 장애가 6회 재시도 뒤에도 실패
    L--xE: INVALID_EVENT_MESSAGE — 깨진 JSON · 빈 본문 · eventId 없음 · challengeId 없이 랭킹 필드 키<br/>또는 원래 예외 (예외 타입이 바뀌어도 횟수는 이어서 센다)
    E->>D: 원문 + 원래 키 + 원래 위치 · 예외 헤더 (스택 트레이스 헤더 제외)
    alt 발행 성공
      Note over E: routinely.kafka.dlt +1 · ERROR 로그<br/>(형식 오류는 클래스명 · 사유만, 일시 장애는 스택 포함)
      E->>K: offset n+1 커밋
    else 발행 실패 (토픽 · 권한 없음)
      Note over E,K: 커밋하지 않는다 → offset n을 다시 읽는다<br/>메시지는 잃지 않지만 파티션이 멈춘다
    end
  end
```

### 4-2. 방장 탈퇴 — 승계 / 삭제 (#159 ✅)

```mermaid
sequenceDiagram
  actor L as 방장
  participant C as challenge-service
  participant S3 as S3
  participant R as routine-service
  participant H as chat-service
  participant Rd as Redis ZSET

  L->>C: POST /challenges/{id}/members/me/leave { newLeaderUserId? }
  Note over C: 챌린지 행 잠금 → 탈퇴 직전 상태 읽기<br/>지목 검증(방장 · 자기 자신 아님 · 다른 활성 멤버) — 실패면 400, 무변경

  alt WAITING + 방장 혼자 — 하드 삭제 ✅ #159
    Note over C: 멤버 행 전부 잠금(랭킹 처리기와 직렬화)<br/>→ summary → members → challenges 삭제<br/>left를 적재하지 않는다
    C->>S3: 커밋 뒤 대표 이미지 삭제 (실패는 경고)
    C->>Rd: 커밋 뒤 DEL ranking:{id} (실패는 경고)
  else 다른 활성 멤버 있음 — 승계 ✅ #159
    Note over C: 지목자, 없으면 joinedAt · id가 가장 이른 멤버
    C-->>R: challenge.member.left (challengeStatus · newLeaderUserId · challengeName) ✅
    Note over R: ACTIVE·ENDED면 챌린지 루틴 is_active = false ✅ #158<br/>WAITING이면 건드리지 않는다(루틴이 아직 없다)
    C-->>H: challenge.member.left ⬜
    Note over H: 방 퇴장 + OWNER 승계 (#77)
    C-->>C: challenge.member.left → 랭킹 Inbox ✅ #158
    C->>Rd: 멤버 잠금 · ACTIVE 아니면 ZREM
  else ACTIVE · ENDED + 방장 혼자
    Note over C: challenge.end() → ENDED<br/>left에는 변경 전 상태 · newLeaderUserId=null
    C-->>R: challenge.member.left (challengeStatus=변경 전 ACTIVE 또는 ENDED) ✅ #158
    Note over R: ACTIVE·ENDED 모두 챌린지 루틴 is_active = false
    C-->>C: challenge.member.left → 랭킹 Inbox ✅ #158
    C->>Rd: 멤버 잠금 · ACTIVE 아니면 ZREM
  end

  Note over C: 삭제 뒤 늦게 온 이 챌린지의 이벤트 → 랭킹 처리기가<br/>"멤버도 챌린지도 없음"을 보고 PROCESSED ✅ #159
```

### 4-3. 탈퇴 소비 — 상태 × 루틴 유무 (#158)

```mermaid
sequenceDiagram
  participant C as challenge-service
  participant K as Kafka
  participant R as routine-service
  participant Rd as Redis ZSET

  C->>C: 챌린지 행 잠금 → status 읽기(변경 전) → member.leave → Outbox
  C-->>K: challenge.member.left {challengeStatus}
  K-->>R: 리스너 — challengeStatus 없음/모름이면 -dlt
  R->>R: Inbox → 루틴 잠금 조회(challengeId, userId)
  alt WAITING
    Note over R: no-op — 루틴이 있어도 재참여 멤버십의 것
  else ACTIVE · ENDED + 루틴 있음
    Note over R: deactivate() + notification.scheduled(active=false)
  else ACTIVE · ENDED + 루틴 없음
    Note over R: 예외 → 재시도(started 대기) → 한도 초과 FAILED
  end
  K-->>C: 랭킹 Inbox
  C->>C: 멤버 잠금 → 지금 ACTIVE인가
  alt 아니다
    C->>Rd: ZREM (summary 유지)
  else ACTIVE (재참여가 먼저 커밋됨)
    Note over C: 건너뛴다 — 재참여 joined가 summary 점수로 ZADD
  end
```

---

## 5. 이 문서를 갱신하는 규칙

**토픽·RPC·구독자가 바뀌면 이 문서를 같은 커밋에서 고친다.** 순서는 아래와 같다.

1. `docs/requirements/event-spec.md` 또는 `grpc-spec.md` — **상세 페이로드**(계약)
2. **이 문서** — 관계도 · 매트릭스 · 상태 배지
3. `docs/product/policies.md` §9 — 그 변경이 규약 결정에서 나왔다면 해당 줄 해소 표시

### 무엇을 고치나

| 상황 | 고칠 곳 |
|---|---|
| 토픽 신설·폐기 | §1 그래프 · §2 매트릭스 |
| 구독자 추가·제거 | §1 그래프 · §2 매트릭스 |
| 페이로드 필드 변경 | `event-spec.md`(상세) + §2 "신설·변경" 표에 한 줄 |
| RPC 추가·시그니처 변경 | §3 그래프 · 표 + `grpc-spec.md` |
| 양단 배선 완료 | **상태 배지를 🟡·⬜ → ✅ 로** |
| 흐름이 바뀌는 결정 | §4 시퀀스 |

> **상태 배지 갱신을 빠뜨리지 않는다.** 이 문서의 값은 "무엇이 아직 안 이어졌는지"가 한눈에 보이는 데 있다.
> 전부 ✅가 되면 그때부터는 관계도로만 쓴다.

### Mermaid를 쓰는 이유

텍스트라서 **diff가 남고 리뷰가 된다.** 이미지 파일이면 누가 언제 무엇을 바꿨는지 알 수 없고, 결국
낡은 그림이 남는다. GitHub·IDE·이 저장소의 마크다운 뷰어에서 그대로 렌더된다.
