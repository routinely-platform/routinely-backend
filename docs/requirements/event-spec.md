# 이벤트 명세 (Kafka Event Specification)

> 서비스 간 비동기 이벤트는 모두 Kafka를 통해 전달된다.
> 모든 이벤트는 Outbox 패턴을 통해 발행되어 DB 커밋과 정합성을 보장한다. (ADR-0012)

---

## 기본 원칙

- **이벤트는 과거형**으로 명명한다 — "이 일이 발생했다"는 사실만 전달
- **이벤트에 명령을 담지 않는다** — 소비자가 무엇을 할지는 소비자가 결정
- **Outbox 경유** — `kafkaTemplate.send()`를 직접 호출하지 않고 outbox 테이블을 거친다. 예외는 수신 실패 격리(DLT) 하나다(#235)
- **멱등성 보장** — 소비자는 `eventId` + inbox 테이블로 중복 처리를 방지한다 (ADR-0013)

---

## 토픽 명명 규칙

```
{도메인}.{집합체}.{과거형 동사}
```

예: `routine.execution.completed`, `challenge.member.joined`

---

## 공통 메시지 필드

모든 이벤트 페이로드에 포함되는 필드:

| 필드 | 타입 | 설명 |
|------|------|------|
| `eventId` | string (UUID) | 이벤트 고유 식별자 — 멱등성 키 |
| `occurredAt` | string (ISO 8601) | 이벤트 발생 시각 — 서버 Clock(`RoutinelyClocks`)에서 만들어 소수부는 **최대 마이크로초 6자리**다(#213). `Instant.toString`이라 소수부 길이는 0 · 3 · 6자리 중 하나다(`.123400` → `.123400`, `.120000` → `.120`, `.000000` → 생략) |

---

## 토픽 목록 요약

| 토픽 | Publisher | Subscriber(s) | Partition Key |
|------|-----------|---------------|---------------|
| `routine.execution.completed` | RoutineService | ChallengeService | `userId` |
| `routine.execution.cancelled` | RoutineService | ChallengeService | `userId` |
| `routine.notification.scheduled` | RoutineService | NotificationService | `userId` |
| ~~`challenge.created`~~ | ~~ChallengeService~~ | ~~RoutineService~~ | ⛔ 제거 — 발행·소비 모두 없음 (ADR-0044, #167) |
| `challenge.started` | ChallengeService | RoutineService, NotificationService, ChatService | `challengeId` |
| `challenge.ended` | ChallengeService | NotificationService, ChatService | `challengeId` |
| `challenge.member.joined` | ChallengeService | ChallengeService(랭킹) · 🔵 v2: RoutineService, ChatService (#118) | `challengeId` |
| `challenge.member.left` | ChallengeService | RoutineService, ChallengeService(랭킹), ChatService, NotificationService(방장 승계) | `challengeId` |
| `chat.message.created` | ChatService | ChatService (전 인스턴스) | `roomId` |

---

## 토픽별 명세

---

### 1. `routine.execution.completed` / `routine.execution.cancelled`

완료 INSERT 또는 취소 DELETE와 **같은 트랜잭션**에서 Outbox에 저장한다.
두 이벤트는 모두 변경 후의 누적 인정 횟수 스냅샷이다. 취소도 감산 명령이 아니다.

| 항목 | 내용 |
|------|------|
| Publisher | RoutineService |
| Partition Key | `userId` |
| Consumer Group | `challenge-service.ranking.routine.execution.completed` / `challenge-service.ranking.routine.execution.cancelled` |

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440000",
  "occurredAt": "2026-09-23T07:00:00Z",
  "userId": 1,
  "routineId": 10,
  "executionId": 100,
  "execDate": "2026-09-20",
  "challengeId": 5,
  "acceptedCount": 12,
  "reachedAt": "2026-09-22T00:00:00Z",
  "revision": 4821
}
```

| 필드 | 타입 | 필수 | 설명 |
|------|------|:----:|------|
| `userId` | long | ✅ | 실행한 사용자 ID |
| `routineId` | long | ✅ | 루틴 인스턴스 ID |
| `executionId` | long | ✅ | 완료 INSERT 또는 취소 DELETE 대상 ID |
| `execDate` | string (yyyy-MM-dd) | ✅ | 수행 날짜. 캡 집계 기준 |
| `challengeId` | long | ❌ | null = 개인 루틴 |
| `acceptedCount` | int | 조건부 | 챌린지 루틴의 캡 적용 누적 인정 횟수(0 이상) |
| `reachedAt` | string (ISO 8601, UTC) | 조건부 | 챌린지 루틴의 **현재 인정 횟수에 도달한 시각**. `acceptedCount = 0`이면 `null`(키는 존재) |
| `revision` | long | 조건부 | 챌린지 루틴만 포함하는 양의 단조 증가 시퀀스 값 |

- 개인 루틴의 실행 이벤트는 랭킹 필드 세 개(acceptedCount/reachedAt/revision)를 **모두 생략**하고
  시퀀스를 사용하지 않는다. 랭킹 소비자는 무시한다.
- **acceptedCount · reachedAt · revision은 한 벌의 완전한 스냅샷이다.** 소비자가 이전 이벤트를 몰라도
  최신 스냅샷 하나로 최종 상태가 정해진다 — 역순 도착·중간 누락에도 결과가 같다.
- reachedAt은 "처음 그 점수를 찍었던 역사적 시각"이 아니라 **현재 남아 있는 완료 기록으로 현재 인정
  횟수를 채운 시각**, 즉 인정된 기록 중 마지막 `completed_at`이다.
  - 주·월 묶음은 `execDate`(scheduled_date) 기준, 인정할 기록은 `completed_at` 오름차순으로 묶음마다 목표 N개까지
  - DAILY·SPECIFIC_DAYS는 모든 완료를 인정
  - 예: 주 3회에서 월·화·수·금 완료 → 3회, 도달 수요일(금은 캡 초과). 화요일을 취소하면 금요일이
    인정 대상이 되어 도달 금요일
  - `completed_at`은 Asia/Seoul 벽시계로 기록된 값이라 서비스 시간대로 해석해 **UTC Instant**로 싣는다
- DAILY/SPECIFIC_DAYS는 완료 건수, WEEKLY_COUNT는 Σ min(주별 완료 수, 목표), MONTHLY_COUNT는 달력 월별 동일 계산.
- 주는 **일요일 00:00~다음 일요일 00:00, Asia/Seoul**. WeekBoundary를 #60과 공유한다.
  시작·종료의 불완전한 주/월에도 목표 횟수를 줄이지 않는다.
- 백필의 occurredAt은 발행 시각, execDate는 과거 수행 날짜다. 집계는 전체 이력의 **execDate**로 묶는다.
- 완료 저장/취소 삭제를 flush한 뒤 재계산한다. 주 3회에서 5→4회로 취소해도 인정 횟수는 3이다.
- 다중 완료는 실행 기록마다 Outbox 1행, 집계도 건마다 다시 계산한다.
- 멱등성 키: 완료는 ROUTINE_EXECUTION:{executionId}:completed, 챌린지 취소는
  ROUTINE_EXECUTION:{executionId}:cancelled:{revision}, 개인 취소는 revision 대신 eventId.
- revision은 routine_event_revision_seq에서 얻는다. 같은 루틴의 완료/취소는 루틴 행 잠금 안에서
  재계산·채번하므로 순서를 직렬화한다. 롤백으로 생긴 시퀀스 결번은 허용한다.

**소비자 처리**

ChallengeService는 Inbox에 저장하고 멤버 행 잠금 안에서 summary의 revision과 비교한다.
**수신 revision ≤ 저장 revision이면 처리 완료로 표시하고 폐기**한다.
최신이면 accepted_count · last_completed_at(= reachedAt, 0회면 null) · revision을 **조건 없이 함께 덮어쓴다.**
소비자는 이전 값과 비교해 시각을 추론하지 않는다 — 추론하면 처리 순서에 따라 결과가 달라진다.
acceptedCount > 0인데 reachedAt이 없거나, 0인데 있으면 계약 위반으로 예외(재시도 → FAILED)다.
**활성 멤버만** Redis ZADD로 절대값을 덮어쓴다. 탈퇴 멤버의 summary는 갱신해도 ZSET에는 넣지 않는다.
Redis 장애 시 DB 트랜잭션을 롤백하여 Inbox 재시도가 가능하다.
동점 등수는 동일하며, 나열은 last_completed_at 빠른 순(NULL 마지막), 이후 userId 순이다.

RoutineService는 이 토픽을 구독하지 않는다. 달성률·스트릭은 조회 시 계산한다(ADR-0043).
NotificationService도 구독하지 않는다. 발송 직전 gRPC CheckNotificationDue로 판정한다(ADR-0045).

---

### 2. `routine.notification.scheduled`

루틴의 **알림 일정이 바뀔 때마다** 그 루틴의 최신 스냅샷을 발행한다. notification-service는 이 스냅샷으로
**다음 발송 시각을 스스로 계산**하고, **보낼지는 발송 직전에 routine-service에 묻는다**(ADR-0045).

| 항목 | 내용 |
|------|------|
| Publisher | RoutineService (Outbox) |
| Partition Key | `userId` |
| Consumer Group | `notification-service.routine.notification.scheduled` |

**현재 배선** — 발행은 아래 발행 시점 전부 배선됐다(개인 루틴 시작·정의/선호 수정·중단 · 챌린지 시작 #157 · 탈퇴 비활성 #158). **NotificationService 소비는 아직 없다**(v2 #68) — 그동안 메시지는 토픽 보존 기간 동안만 남는다.

**발행 시점** — 루틴 시작(개인 · 챌린지 #157) · 선호 시각/요일 수정 · 정의 수정 · 중단 · 챌린지 탈퇴 비활성(#158)

**Payload**

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440001",
  "occurredAt": "2026-09-13T08:00:00Z",
  "userId": 1,
  "routineId": 42,
  "revision": 4822,
  "title": "아침 러닝",
  "active": true,
  "scheduleType": "WEEKLY_COUNT",
  "daysOfWeek": null,
  "targetCount": 3,
  "preferredTime": "07:00",
  "preferredDays": ["MON", "WED", "FRI"],
  "startedAt": "2026-09-01",
  "endedAt": null
}
```

| 필드 | 타입 | 필수 | 설명 |
|------|------|:----:|------|
| `userId` | long | ✅ | 알림 수신 대상 |
| `routineId` | long | ✅ | **루틴 인스턴스 ID** — 템플릿 ID가 아니다(ADR-0040) |
| `revision` | long | ✅ | `routine_event_revision_seq` 값. 같은 루틴의 스냅샷은 루틴 행 잠금 안에서 채번해 커밋 순서와 같다 |
| `title` | string | ✅ | 알림에 표시할 루틴 제목 |
| `active` | boolean | ✅ | `false`면 이 루틴의 예약을 지운다 |
| `scheduleType` | string | ✅ | `DAILY` · `SPECIFIC_DAYS` · `WEEKLY_COUNT` · `MONTHLY_COUNT` |
| `daysOfWeek` | string[] | ❌ | `SPECIFIC_DAYS`만 |
| `targetCount` | int | ❌ | 빈도형만 |
| `preferredTime` | string (HH:mm) | ❌ | **정각에 보낸다.** null이면 `ROUTINE_START`를 보내지 않는다 |
| `preferredDays` | string[] | ❌ | 빈도형 리마인더를 보낼 요일 — 없으면 보내지 않는다 |
| `startedAt` | string (yyyy-MM-dd) | ✅ | |
| `endedAt` | string (yyyy-MM-dd) | ❌ | null = 무기한(ADR-0041) |

**소비자 처리**

- **NotificationService**: 스냅샷을 저장하고 `notification_schedules`의 **다음 1건**을 UPSERT한다
  - `ROUTINE_START` — `preferredTime` 정각. 지정형은 수행 요일, 빈도형은 `preferredDays`에만.
    `preferredTime`이 null이거나 `active = false` · 기간 종료면 **지운다**
  - `DEADLINE` — 사용자에게 활성 루틴이 하나라도 있으면 매일 21:00 1건 유지
  - 늦게 온 옛 스냅샷(`revision`이 저장된 것 이하)은 버린다. `occurredAt`은 인스턴스 간 시계 차이에
    약해 순서 판정에 쓰지 않는다 — 폴러가 여럿이면 Kafka 도착 순서도 보장되지 않는다
- **보낼지는 발송 직전에** routine-service gRPC `CheckNotificationDue`로 묻는다 — 이 이벤트에는 완료 상태가 없다

> 이전 설계(PGMQ enqueue · `nextSendAt` 하나 · `routineTemplateId` · 5분 전 06:55)는 **ADR-0045로 대체**됐다(2026-09-13).
> Next-One(루틴 · 유형마다 PENDING 1건)은 유지된다 — 소비 구현은 #68

---

### 3. `challenge.started`

챌린지 시작일이 도래해 스케줄러가 WAITING → ACTIVE 상태 전이를 완료했을 때 발행한다. (ADR-0033)

**자기완결적 페이로드다** — 소비자가 추가 RPC 없이 멤버별 루틴·채팅방을 만들 수 있도록 챌린지가 소유한 루틴 정의,
시작 시점 멤버, 방장을 함께 싣는다 (ADR-0044 §6.2, #167).

| 항목 | 내용 |
|------|------|
| Publisher | ChallengeService (상태 전이 스케줄러) |
| Partition Key | `challengeId` |
| Consumer Group | `routine-service.challenge.started` / `notification-service.challenge.started` / `chat-service.challenge.started` |

**Payload**

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440005",
  "occurredAt": "2025-03-01T00:00:00Z",
  "challengeId": 5,
  "challengeName": "30일 러닝 챌린지",
  "startedAt": "2025-03-01",
  "endedAt": "2025-03-31",
  "routineTitle": "저녁 러닝 30분",
  "categoryCode": "EXERCISE",
  "scheduleType": "SPECIFIC_DAYS",
  "daysOfWeek": ["MON", "WED", "FRI"],
  "targetCount": null,
  "leaderUserId": 100,
  "members": [
    { "userId": 100, "joinedAt": "2025-02-20" },
    { "userId": 200, "joinedAt": "2025-02-25" }
  ]
}
```

| 필드 | 타입 | 필수 | 설명 |
|------|------|:----:|------|
| `eventId` | string (UUID) | ✅ | Inbox 멱등성 키 |
| `occurredAt` | string (ISO 8601) | ✅ | 이벤트 발생 시각 |
| `challengeId` | long | ✅ | 챌린지 ID |
| `challengeName` | string | ✅ | 챌린지 이름 |
| `startedAt` | string (yyyy-MM-dd) | ✅ | 챌린지 시작일 |
| `endedAt` | string (yyyy-MM-dd) | ✅ | 챌린지 종료일 |
| `routineTitle` | string | ✅ | 루틴 제목 → `routines.title` |
| `categoryCode` | string | ✅ | 챌린지 카테고리 = 루틴 카테고리 → `routines.category_code` |
| `scheduleType` | string | ✅ | `DAILY` \| `SPECIFIC_DAYS` \| `WEEKLY_COUNT` \| `MONTHLY_COUNT` |
| `daysOfWeek` | string[] | ❌ | MON~SUN 코드 리스트. `SPECIFIC_DAYS`일 때만 존재, 그 외 `null` → 비트마스크로 바꿔 `routines.days_of_week` |
| `targetCount` | int | ❌ | `WEEKLY_COUNT`(1~6) / `MONTHLY_COUNT`(1~28)일 때만 존재, 그 외 `null` |
| `leaderUserId` | long | ✅ | 시작 시점 방장 — 채팅방 `OWNER` (ADR-0046). 활성 방장이 없으면 챌린지를 시작하지 않고 건너뛴다 |
| `members` | object[] | ✅ | **시작 시점 `ACTIVE` 멤버만**, 참여 순. 방장 포함 |
| `members[].userId` | long | ✅ | 멤버 사용자 ID |
| `members[].joinedAt` | string (yyyy-MM-dd) | ✅ | 참여일(Asia/Seoul). 재참여면 마지막 참여일 |

> `routineTemplateId`는 싣지 않는다 — 챌린지 루틴에는 템플릿이 없다 (ADR-0044).
> 선호 수행 시각은 싣지 않는다. 멤버 각자가 본인 `routines` 인스턴스에서 설정한다 (ADR-0035).

**소비자 처리**

- **RoutineService**: 페이로드의 멤버마다 `routines` 인스턴스를 만들고 **루틴 정의를 복사**한다(ADR-0032 · ADR-0040 · ADR-0044, #157). 실행 기록은 만들지 않는다 — 희소 저장(ADR-0038)
- **NotificationService**: 챌린지 멤버 전원에게 "챌린지가 시작되었습니다" 알림 발송
- **ChatService**: **채팅방을 만들고**(챌린지당 1개) 페이로드 멤버로 `chat_room_members`를 채운 뒤 SYSTEM 메시지 발행 ("챌린지가 시작되었습니다"). 방장(`OWNER`)은 페이로드의 **`leaderUserId`** 로 정한다 (ADR-0046)

---

### 4. `challenge.member.joined`

사용자가 챌린지에 참여했을 때 발행한다. **챌린지 생성 시 방장 참여로도 발행한다**(`role: LEADER`, #183) —
챌린지 저장과 같은 트랜잭션에서 적재한다.

| 항목 | 내용 |
|------|------|
| Publisher | ChallengeService |
| Partition Key | `challengeId` |
| Consumer Group | `challenge-service.ranking.member.joined` · 🔵 v2: `routine-service.challenge.member.joined` / `chat-service.challenge.member.joined` |

**Payload**

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440002",
  "occurredAt": "2025-02-15T09:00:00Z",
  "challengeId": 5,
  "challengeName": "30일 러닝 챌린지",
  "userId": 1,
  "role": "MEMBER"
}
```

| 필드 | 타입 | 필수 | 설명 |
|------|------|:----:|------|
| `challengeId` | long | ✅ | 챌린지 ID |
| `challengeName` | string | ✅ | 챌린지 이름 (알림 메시지 활용) |
| `userId` | long | ✅ | 참여한 사용자 ID |
| `userNickname` | string | ❌ | 참여한 사용자 닉네임. MVP ChallengeService에는 UserService 조회 클라이언트가 없어 미포함 |
| `role` | string | ✅ | `LEADER` \| `MEMBER` |

**소비자 처리**

- **ChallengeService** (`challenge-service.ranking.member.joined`): 랭킹 행 초기화 (#48) — 0회 summary + `ZADD 0`.
  방장도 이 경로로 시드를 받아 첫 인증 전에도 랭킹 목록 · `totalMembers`에 포함된다 (#183).
  summary 행이 이미 있으면(재참여 · 완료 이벤트가 먼저 처리됨) 0으로 되돌리지 않고, 멤버가 지금 `ACTIVE`면 **기존 점수로 `ZADD`** 한다 (#158)
- 🔵 **v2 RoutineService**: `ACTIVE` 재참여 시 챌린지 루틴 인스턴스 복원 (#118)
- 🔵 **v2 ChatService**: `ACTIVE` 참여 시 `chat_room_members` 추가 + SYSTEM 메시지

> **MVP에서 RoutineService·ChatService는 구독하지 않는다.** 참여는 시작 전에만 가능해 루틴 인스턴스도 채팅방도 아직 없다 — 시작 시점 멤버는 `challenge.started` 페이로드로 한꺼번에 들어온다.
> **NotificationService도 구독하지 않는다.** 멤버 참여 알림은 없다(`policies.md` §8). 실행 기록 사전 생성은 폐기됐다(ADR-0038)

---

### 5. `challenge.member.left`

사용자가 챌린지를 탈퇴하거나 추방되었을 때 발행한다.

| 항목 | 내용 |
|------|------|
| Publisher | ChallengeService |
| Partition Key | `challengeId` |
| Consumer Group | `routine-service.challenge.member.left` / `challenge-service.ranking.member.left` / `chat-service.challenge.member.left` / `notification-service.challenge.member.left` |

**Payload**

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440003",
  "occurredAt": "2025-02-15T10:00:00Z",
  "challengeId": 5,
  "userId": 1,
  "reason": "LEFT",
  "challengeStatus": "ACTIVE",
  "newLeaderUserId": 3,
  "challengeName": "아침 6시 기상"
}
```

| 필드 | 타입 | 필수 | 설명 |
|------|------|:----:|------|
| `challengeId` | long | ✅ | 챌린지 ID |
| `userId` | long | ✅ | 탈퇴/추방된 사용자 ID |
| `reason` | string | ✅ | `LEFT` \| `EXPELLED` |
| `challengeStatus` | string | ✅ | `WAITING` \| `ACTIVE` \| `ENDED` — **탈퇴 트랜잭션이 챌린지 행을 잠근 직후, 탈퇴 처리로 바뀌기 전의 상태** (#158). 혼자 남은 방장이 `ACTIVE` 챌린지를 나가면 같은 트랜잭션에서 `ENDED`로 바뀌지만 여기에는 `ACTIVE`가 실린다. `ENDED`는 이미 끝난 챌린지에서 탈퇴할 때만 실린다 |
| `newLeaderUserId` | long \| null | — | 이 탈퇴로 방장이 된 사용자 (#159). 방장이 다른 활성 멤버를 남기고 나갈 때만 값이 있다 — 지목한 사람, 없으면 `joinedAt, id`가 가장 이른 멤버. 일반 멤버 탈퇴 · 혼자 남은 방장 탈퇴(`ENDED` 전환)는 `null` |
| `challengeName` | string | — | 탈퇴 당시 챌린지 제목 (#159). `challenge.member.joined`와 같은 필드명 |

**#159 이전 메시지와의 호환.** 두 필드는 #159에서 붙었다. 그 전에 적재 · 발행된 `left`에는 **키 자체가 없다.** 소비자는 키가 없는 것과 `null`을 같게 읽는다(승계 정보 없음). 지금 두 소비자(routine · 랭킹)는 이 두 필드를 쓰지 않으며, 옛 형식 · `null` · 값이 든 형식을 모두 같은 규칙으로 처리한다 — 두 리스너의 수신 검사는 아는 필드만 보고, routine 페이로드는 모르는 필드를 무시한다(`@JsonIgnoreProperties(ignoreUnknown = true)`). 세 형식은 두 서비스의 리스너 · 처리기 테스트로 고정했다.

**발행하지 않는 경우 — 시작 전 빈 챌린지의 하드 삭제 (#159).** `WAITING` 챌린지에서 방장 혼자 남아 나가면 챌린지 · 멤버 · 랭킹 행을 지우고 **`left`를 적재하지 않는다**(`challenge.deleted` 같은 별도 이벤트도 없다). 시작 전이라 routine-service에는 이 챌린지의 루틴이 없고, 채팅방도 아직 없다. 삭제 전에 적재된 이 챌린지의 이벤트가 늦게 도착하면 랭킹 처리기는 "챌린지가 없다"를 보고 할 일 없이 `PROCESSED`로 끝낸다(아래).

**소비자 처리**

- **RoutineService** (`routine-service.challenge.member.left`, #158): 잠금 조회(`findLockedByChallengeIdAndUserId`)로 그 멤버의 챌린지 루틴을 읽고 `challengeStatus`로 판정한다. 하드 삭제하지 않는다 — 실행 기록은 남아 달력에 그대로 보인다 (ADR-0038)

  | `challengeStatus` | 루틴 있음 | 루틴 없음 |
  |---|---|---|
  | `WAITING` | **건드리지 않는다** — 챌린지 루틴은 `challenge.started`에서만 생기므로, 시작 전 탈퇴 때 보이는 루틴은 재참여한 뒤의 멤버십 것이다 | PROCESSED (할 일 없음) |
  | `ACTIVE` · `ENDED` | `deactivate()` + 같은 트랜잭션에서 `routine.notification.scheduled`(`active=false`). 이미 비활성이어도 다시 싣는다 — revision이 붙은 스냅샷이라 소비자가 덮어쓴다(개인 루틴 중단과 같다) | `challenge.started` 미처리로 보고 **예외 → Inbox 재시도**, `MAX_RETRY`(5) 초과 실패 기록에서 `FAILED` |

  - `challengeStatus`가 없거나 위 세 값이 아니면 리스너가 **형식 오류**로 `challenge.member.left-dlt`에 격리한다. 이 소비 그룹은 커밋된 오프셋이 없으면 브로커에 아직 보존된 가장 오래된 레코드부터 읽으므로(`auto-offset-reset: earliest`) 필드가 생기기 전의 `left`가 여기로 갈 수 있다
  - 리스너는 판정 입력을 **수신 단계에서** 검사해 어긋나면 같은 DLT로 보낸다 — 중복 키(ADR-0014) · 첫 JSON 값 뒤에 남은 토큰 · `eventId` 텍스트(100자 이하 — `message_id VARCHAR(100)`, 코드 포인트로 센다) · jsonb가 거절하는 문자(문자열 · 키 안의 `\u0000` 이스케이프 · 짝 없는 서로게이트) · 정수가 아닌 숫자(어느 필드든 — `1e131072`는 jsonb가 거절하고, `1e1000`은 1,001자리로 바뀌어 처리 단계에서 다시 읽지 못한다. 계약의 숫자는 모두 정수다) · `challengeId` · `userId` **정수 노드**(`200.9` · `"200"` 거부 — Jackson 기본값은 소수를 잘라 받는다) · `reason` · `occurredAt` 문자열 · 나머지 필드 타입. 처리 단계로 넘어간 메시지는 형식 오류로 실패하지 않으므로, 처리 실패 로그에 본문 조각이 든 Jackson 예외가 남지 않는다
  - **알려진 한계:** 재시도는 시간을 보장하지 않는다. Inbox 스케줄러는 `RECEIVED`를 ID순 100건씩 처리하고 같은 `aggregate_id`를 보류하지 않으므로, `challenge.started`가 `left`의 재시도 한도 안에 처리되지 않으면 `left`는 `FAILED`로 남고 수동 재처리가 필요하다. 그동안 탈퇴 멤버의 루틴이 켜진 채 남는다(완료는 gRPC 멤버 검증에서 막힌다)
- **ChallengeService** (`challenge-service.ranking.member.left`, #158): 멤버 행을 잠그고 **지금도 `ACTIVE`가 아닐 때만** ZSET `ZREM`. summary 행은 지우지 않는다 — 재참여 `challenge.member.joined`가 그 점수로 ZSET에 복원한다
  - **멤버 행이 없을 때 (#159):** 챌린지도 없으면 하드 삭제된 챌린지의 늦은 이벤트로 보고 **할 일 없이 `PROCESSED`**. 챌린지는 있는데 멤버만 없으면 지금처럼 예외 → 재시도 → `FAILED`. 같은 규칙을 `joined` · `routine.execution.completed` · `cancelled` 처리에도 쓴다. 챌린지 ID는 재사용되지 않고(IDENTITY) 하드 삭제 경로는 하나뿐이라 "챌린지가 없다 = 삭제됐다"가 성립한다. **전제:** 이벤트는 challenge-service가 존재하는 챌린지에 대해 Outbox로 적재한 것만 들어온다. 존재한 적 없는 ID를 담은 형식상 유효한 메시지도 같은 판정으로 `PROCESSED`가 된다 — 정상 발행 경로에서는 생기지 않으므로 구분하지 않는다
  - 리스너는 `eventId`가 100자(코드 포인트) 이하 문자열이 아니거나, ZREM 대상인 `challengeId` · `userId`가 **정수 노드**가 아니면(`200.9` · `"200"`) 형식 오류로 DLT에 보낸다. 랭킹 리스너 공통으로 첫 JSON 값 뒤에 남은 토큰과 jsonb가 거절하는 문자(`\u0000` · 짝 없는 서로게이트)와 정수가 아닌 숫자도 형식 오류다 — 원문이 Inbox `payload`(jsonb)에 그대로 들어가고, 저장 실패는 재시도로 복구되지 않는다
  - 멤버 버전 없이 joined/left 순서 역전을 흡수한다 — 두 처리 모두 DB의 현재 멤버 상태로 판단하므로 소비 순서와 무관하게 수렴한다. **단, 모든 이벤트가 성공 처리될 때만이다.** ZREM 뒤 재참여 `joined`의 Redis 쓰기가 재시도 한도를 넘기면 DB는 `ACTIVE`인데 ZSET에서 빠진 채 남는다 — ZSET 재구축 경로가 없는 기존 한계다. 멤버 버전은 routine-service가 `joined`를 소비하는 v2(#118)에서 넣는다
- **ChatService**: `chat_room_members` 비활성화 + `left_at` · `newLeaderUserId`가 있으면 `OWNER` 승계 · SYSTEM 메시지. **방이 아직 없으면(`WAITING`) 할 일이 없다**
- **NotificationService**: `newLeaderUserId`가 있으면 **새 방장에게** `CHALLENGE_EVENT`(방장 승계) (`policies.md` §8).
  알림 제목에 챌린지 이름이 필요하다 — notification-service는 챌린지 정보를 갖지 않으므로 **`challengeName`을 페이로드에 싣는다**(`newLeaderUserId`와 함께 #159)

---

### 6. `challenge.ended`

챌린지가 ACTIVE → ENDED로 전이됐을 때 발행한다 — 종료일이 지나 스케줄러가 전이할 때(ADR-0033), **`ACTIVE`에서 마지막 멤버가 나가 끝날 때**.

> **MVP에서 발행한다 (2026-09-13 정정).** 전에는 "구독자가 v2에서 구현될 때 활성화"라 적었는데, MVP에 구독자가 둘 있다 —
> 종료 알림(`policies.md` §8)과 채팅 종료 SYSTEM · 발송 차단(#162).
> **지금 코드는 `ACTIVE → ENDED` 전이만 하고 발행하지 않는다**(`ChallengeStatusTransitionScheduler` · `ChallengeService`의 `end()` 두 곳) — 발행은 **#179**

| 항목 | 내용 |
|------|------|
| Publisher | ChallengeService (상태 전이 스케줄러) |
| Partition Key | `challengeId` |
| Consumer Group | `notification-service.challenge.ended` / `chat-service.challenge.ended` |

**Payload**

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440006",
  "occurredAt": "2025-04-01T00:00:00Z",
  "challengeId": 5,
  "challengeName": "30일 러닝 챌린지",
  "endedAt": "2025-03-31",
  "members": [ { "userId": 1 }, { "userId": 2 } ]
}
```

| 필드 | 타입 | 필수 | 설명 |
|------|------|:----:|------|
| `challengeId` | long | ✅ | 챌린지 ID |
| `challengeName` | string | ✅ | 챌린지 이름 |
| `endedAt` | string (yyyy-MM-dd) | ✅ | 챌린지 종료일 |
| `members` | object[] | ✅ | **종료 시점의 활성 멤버** `[{ userId }]` — notification-service는 멤버 목록을 갖지 않는다 (2026-09-13 추가) |

**소비자 처리**

- **NotificationService**: 페이로드 `members` 전원에게 `CHALLENGE_EVENT` 종료 알림
- **ChatService**: SYSTEM 메시지 발행 ("챌린지가 종료되었습니다") · 이후 **발송 차단, 조회는 허용** (#162)

> **RoutineService는 구독하지 않는다.** 루틴 기간 = 챌린지 기간이라 종료 다음 날부터 대상이 아니게 된다(ADR-0038) — 마감 처리할 행이 없다(희소 저장). 최종 순위는 랭킹 조회가 곧 요약이다(`policies.md` §4)

---

### 7. `chat.message.created`

채팅 메시지가 PostgreSQL에 저장되었을 때 발행한다.
ChatService 멀티 인스턴스 간 WebSocket 브로드캐스트 용도. (ADR-0016)

| 항목 | 내용 |
|------|------|
| Publisher | ChatService (메시지를 수신한 인스턴스) |
| Partition Key | `roomId` — 방 단위 메시지 순서 보장 |
| Consumer Group | **인스턴스마다 다른 그룹** — `chat-service.broadcast.{instanceId}` (ADR-0016 보완) |

**Payload**

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440004",
  "occurredAt": "2025-02-15T10:05:00Z",
  "roomId": 1,
  "messageId": 200,
  "senderId": 1,
  "senderNickname": "김루틴",
  "content": "오늘도 달렸습니다!",
  "messageType": "TEXT",
  "sentAt": "2025-02-15T10:05:00Z"
}
```

| 필드 | 타입 | 필수 | 설명 |
|------|------|:----:|------|
| `roomId` | long | ✅ | 채팅방 ID (내부 식별자 · 파티션 키) |
| `challengeId` | long | ✅ | 구독 주소 `/sub/chat/challenges/{challengeId}` — 받는 인스턴스가 방 번호로 챌린지를 다시 찾지 않게 (ADR-0046, 2026-09-13 추가) |
| `messageId` | long | ✅ | 저장된 메시지 ID — 클라이언트 중복 제거 키 |
| `senderId` | long | ❌ | 발신자 사용자 ID — **SYSTEM이면 null** (`ck_cm_sender_id`) |
| `senderNickname` | string | ❌ | 발신자 닉네임 — SYSTEM이면 null. user-service `GetUsers`(#153)로 얻는다 |
| `content` | string | ✅ | 메시지 내용 |
| `messageType` | string | ✅ | `TEXT` \| `SYSTEM` (`IMAGE`는 v2) |
| `systemType` | string | ❌ | SYSTEM일 때 — `STARTED` \| `ENDED` \| `MEMBER_LEFT` \| `LEADER_CHANGED` (2026-09-13 추가) |
| `targetUserId` | long | ❌ | `MEMBER_LEFT`면 나간 사람 — **받은 인스턴스가 그 사용자의 구독을 끊는다**(ADR-0046 §6) · `LEADER_CHANGED`면 새 방장 |
| `sentAt` | string (ISO 8601) | ✅ | 메시지 전송 시각 |

**소비자 처리**

- **ChatService (전 인스턴스)**: 자신의 WebSocket 세션 중 해당 `roomId` 구독자에게 브로드캐스트
- 해당 방에 연결된 세션이 없는 인스턴스는 consume 후 아무 동작도 하지 않는다

> **그룹을 인스턴스마다 따로 둔다 (2026-09-13 정정).** 전에는 "전 인스턴스 동일 그룹"이라 적었다. 그런데 같은 그룹이면
> 파티션 하나를 **한 인스턴스만** 받는다 — 다른 인스턴스에 붙은 사람은 메시지를 못 받아 **브로드캐스트가 되지 않는다.**
>
> - 그룹이 인스턴스마다 다르면 **모든 인스턴스가 모든 메시지를 받는다.** 방 단위 순서는 partition key `roomId`로 인스턴스마다 지켜진다
> - **Inbox를 쓰지 않는다** — `chat_inbox`는 인스턴스들이 함께 쓰는 표라, 먼저 받은 인스턴스가 행을 넣으면 나머지는 중복으로 보고 건너뛴다.
>   브로드캐스트는 DB에 쓰지 않아 두 번 전달돼도 해롭지 않다 — 클라이언트가 `messageId`로 거른다
> - 새로 뜬 인스턴스는 **최신 위치부터** 읽는다(`auto.offset.reset=latest`). 연결이 끊긴 사이 놓친 메시지는 클라이언트가 재연결 뒤 REST로 채운다
> - `@RetryableTopic`·DLT를 붙이지 않는다 — 인스턴스마다 재시도 토픽이 생기고, 늦게 도착한 브로드캐스트는 쓸모가 없다

---

## Outbox 발행 흐름

```
@Transactional
├── 도메인 데이터 저장
└── outbox 테이블 INSERT (status=PENDING, topic=..., payload=...)

[Outbox Worker — 별도 스케줄러]
└── PENDING 레코드 polling
    └── Kafka publish 성공
        └── status=PUBLISHED 업데이트
```

이벤트 발행 실패 시 outbox 레코드는 PENDING 상태를 유지하여 다음 polling 주기에 재시도된다.

---

## 수신 실패 격리 — DLT (#235)

Inbox에 **저장하지 못한** 메시지는 `{원래 토픽}-dlt`로 옮긴다(ADR-0014 개정). 처리 단계의 실패는 여전히 Inbox `FAILED`다.

| 항목 | 값 |
|---|---|
| 토픽 | `{원래 토픽}-dlt` — 예: `challenge.started-dlt`, `routine.execution.completed-dlt`. **배포 전제**: 브로커 자동 생성, 또는 미리 생성 + 서비스 계정 쓰기 권한. 없으면 발행이 실패해 원래 오프셋이 넘어가지 않는다. **보존 기간은 원래 토픽 이상** — 원문이 DLT에만 있다 |
| 키 · 값 | 원래 메시지 그대로. 파티션은 지정하지 않고 원래 키로 프로듀서가 고른다 |
| 헤더 | Spring Kafka `kafka_dlt-*` — 원래 토픽 · 파티션 · 오프셋 · 컨슈머 그룹 · 예외 클래스 · 메시지. **스택 트레이스 헤더는 뺀다** — 스택은 격리 시점 `ERROR` 로그에 남는다(형식 오류는 원인 사슬 클래스명 · 사유만) |
| 들어가는 경우 | 일시 장애 재시도 6회 소진, 또는 형식 오류(`INVALID_EVENT_MESSAGE` — 깨진 JSON · 빈 본문 · `eventId` 누락 · completed/cancelled에서 `challengeId` 없이 랭킹 필드 **키**가 있음 — 값이 `null`이어도 · 중복 키)는 즉시. 일시 장애 횟수는 예외 타입이 바뀌어도 이어서 센다 |
| 발행 주체 | 해당 리스너를 가진 서비스의 컨슈머 에러 핸들러(`KafkaConsumerErrorConfig`) — Outbox를 거치지 않는다 |
| 지표 | `routinely.kafka.dlt{service, topic}` |
| 구독자 | 없음. 원인을 고친 뒤 원래 토픽에 다시 넣는다 — 같은 `eventId`면 Inbox가 중복을 거른다 |
| 붙이지 않는 리스너 | `chat.message.created`(브로드캐스트, 위 §7) |
| 원문 위치 | **DLT에만 둔다.** 리스너와 격리 로그는 형식 오류면 토픽 · 파티션 · 오프셋 · 길이만(키 제외), 발행 로그는 레벨과 무관하게 토픽 · 파티션 · 예외만 남긴다 |

