# ADR-0014: Kafka 이벤트 발행-소비 복원력 전략

## Status
Accepted

---

## Context

Routinely는 서비스 간 비동기 이벤트 전달에 Kafka를 사용하며,
Producer 측에서는 Outbox 패턴으로 DB 커밋과 이벤트 발행의 정합성을 보장한다. (ADR-0006 참고)

그러나 다음 문제들이 남아 있다:

**Producer 측:**

1. **Kafka 발행 실패** — Outbox Worker가 이벤트를 Kafka에 발행했지만, 실제로는 Broker에 도달하지 못한 경우. Outbox 테이블에서 조회하여 발행을 시도한 뒤 상태를 SENT로 변경하면, 실패한 이벤트는 더 이상 재시도되지 않는다.

**Consumer 측:**

2. **메시지 처리 실패** — Consumer가 이벤트를 수신했지만 처리 중 예외가 발생하면 이벤트가 유실될 수 있다.
3. **중복 수신** — Kafka는 At-Least-Once 전달을 보장하므로, 동일 메시지가 여러 번 전달될 수 있다.
4. **최종 실패 처리** — 재시도를 반복해도 실패하는 메시지에 대한 처리 전략이 필요하다.

Producer(Outbox)가 "이벤트를 반드시 발행"하는 것을 보장한다면,
Consumer는 "이벤트를 반드시, 그리고 정확히 한 번 처리"하는 것을 보장해야 한다.

---

## Decision

Routinely의 Kafka 이벤트 파이프라인 복원력은 **Producer는 Outbox, Consumer는 Inbox(수신·처리 분리, B 방식)** 로 확보한다.

**Producer 측:**
1. **Outbox Worker 비동기 ACK** — Kafka Broker의 ACK를 확인한 후에만 outbox 상태 변경

**Consumer 측 (채택):**
2. **Inbox 패턴 (수신·처리 분리)** — 수신은 `RECEIVED`로 저장 후 즉시 오프셋 커밋, 처리는 폴링 스케줄러가 담당.
   중복 방지(멱등성) + 재시도(`retry_count`) + 최종 실패 격리(`FAILED`)를 **하나의 inbox 테이블**로 해결한다.

**검토했으나 미채택한 대안:**
- **@RetryableTopic** — 처리 실패 시 retry 토픽 기반 자동 재시도 (개념은 §2)
- **DLT (Dead Letter Topic)** — 최종 실패 메시지를 별도 토픽으로 격리 (개념은 §4)

> **2026-12-09 개정(#235)** — DLT를 **수신(Inbox 저장) 단계에 한해** 도입했다. 처리 단계의 최종 실패 격리는
> 여전히 Inbox `FAILED`다. 아래 [개정 — 수신 실패는 DLT로 격리한다](#개정-2026-12-09-235--수신-실패는-dlt로-격리한다) 참고.
>
> 아래 §2·§4는 **미채택 대안**의 개념 설명으로 남겨둔다. 실제 구현은 Inbox B 방식이며,
> `@RetryableTopic`·DLT의 역할(재시도·최종 실패 격리)을 Inbox 상태 모델(`RECEIVED`/`retry_count`/`FAILED`)이
> 대체한다. 채택 근거는 아래 [구현 현황](#구현-현황--채택-inbox-수신처리-분리b-방식) 절 참고.

---

## 1. Outbox Worker 비동기 ACK — Kafka 발행 보장

### 문제

Outbox Worker가 outbox 테이블에서 PENDING 이벤트를 조회하여 Kafka에 발행한다.
이때 발행 직후 바로 상태를 SENT로 변경하면, 실제 Kafka Broker에 도달하지 못한 이벤트가 유실된다.

```
[위험한 흐름]
1. outbox 테이블에서 PENDING 이벤트 조회
2. kafkaTemplate.send() 호출
3. 상태를 SENT로 변경 ← Kafka Broker에 도달했는지 모르는 상태에서 변경
4. 실제로는 네트워크 오류로 Kafka에 도달 실패
5. 이벤트 유실 (outbox에서 더 이상 조회되지 않음)
```

### 해결: Kafka Producer 비동기 ACK 콜백

`KafkaTemplate.send()`는 `CompletableFuture<SendResult>`를 반환한다.
Kafka Broker가 메시지를 수신하고 ACK를 보내야만 성공으로 처리한다.

```java
@Component
@RequiredArgsConstructor
public class OutboxWorker {

    private final OutboxRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;

    @Scheduled(fixedDelay = 1000)
    public void publishPendingEvents() {
        List<OutboxEvent> events = outboxRepository.findByStatus(OutboxStatus.PENDING);

        for (OutboxEvent event : events) {
            kafkaTemplate.send(event.getTopic(), event.getKey(), event.getPayload())
                .whenComplete((result, ex) -> {
                    if (ex == null) {
                        // Kafka Broker ACK 수신 성공 → SENT로 변경
                        event.markAsSent();
                        outboxRepository.save(event);
                    } else {
                        // Kafka 발행 실패 → PENDING 유지 (다음 polling에서 재시도)
                        log.error("Kafka publish failed - eventId: {}, topic: {}",
                            event.getEventId(), event.getTopic(), ex);
                        event.incrementRetryCount();
                        outboxRepository.save(event);
                    }
                });
        }
    }
}
```

### 동작 흐름

```
1. outbox 테이블에서 PENDING 이벤트 조회
2. kafkaTemplate.send() 호출 (비동기)
3. Kafka Broker가 메시지 수신 후 ACK 반환
4. ACK 성공 콜백 → outbox 상태를 SENT로 변경
5. ACK 실패 콜백 → PENDING 유지 + retry_count 증가 → 다음 polling에서 재시도
```

### 핵심 원칙

- **ACK를 받기 전에는 절대 상태를 변경하지 않는다.**
- 네트워크 오류, Broker 장애 등으로 ACK가 오지 않으면 PENDING 상태가 유지되어 자동 재시도된다.
- 이로 인해 동일 이벤트가 중복 발행될 수 있지만, Consumer 측 Inbox 패턴이 이를 방어한다.

---

## 2. (미채택 대안) @RetryableTopic — 자동 재시도

> 이 절은 **검토했으나 채택하지 않은 대안**의 개념 설명이다. 실제 재시도는 Inbox `retry_count`로 처리한다([구현 현황](#구현-현황--채택-inbox-수신처리-분리b-방식) 참고).

### 개념

Spring Kafka의 `@RetryableTopic`을 사용하여
Consumer 처리 실패 시 별도의 retry topic으로 메시지를 이동시켜 자동 재시도한다.

### 동작 흐름

```
routine.execution.done (원본 토픽)
  → 처리 실패
  → routine.execution.done-retry-0 (1차 재시도, 1초 후)
  → routine.execution.done-retry-1 (2차 재시도, 2초 후)
  → routine.execution.done-retry-2 (3차 재시도, 4초 후)
  → routine.execution.done-dlt (DLT, 최종 실패)
```

### 적용 예시

```java
@RetryableTopic(
    attempts = "4",
    backoff = @Backoff(delay = 1000, multiplier = 2),
    dltStrategy = DltStrategy.ALWAYS_RETRY_ON_ERROR
)
@KafkaListener(topics = "routine.execution.done")
public void handleRoutineCompleted(RoutineCompletedEvent event) {
    // 처리 로직
}
```

### 선택 이유

- Spring Kafka 네이티브 지원 — 별도 인프라 불필요
- Exponential Backoff — 일시적 장애(네트워크, DB 타임아웃)에 효과적
- 토픽 기반 격리 — retry 메시지가 원본 토픽의 처리를 블로킹하지 않음

---

## 3. Inbox 패턴 — 중복 처리 방지

### 개념

Consumer가 이벤트를 처리하기 전에 `inbox` 테이블에 event_id를 기록한다.
동일한 event_id가 이미 존재하면 중복으로 판단하고 처리를 스킵한다.

### 테이블 구조

```sql
CREATE TABLE inbox (
    event_id    UUID PRIMARY KEY,
    topic       VARCHAR(255) NOT NULL,
    processed_at TIMESTAMP NOT NULL DEFAULT now()
);
```

### 처리 흐름

```
1. 이벤트 수신
2. inbox 테이블에서 event_id 조회
3. 이미 존재 → 스킵 (중복)
4. 존재하지 않음 → 비즈니스 로직 처리 + inbox에 event_id 저장 (같은 트랜잭션)
```

### 적용 예시

```java
@Transactional
public void process(DomainEvent event) {
    if (inboxRepository.existsById(event.getEventId())) {
        log.info("Duplicate event skipped: {}", event.getEventId());
        return;
    }

    // 비즈니스 로직 처리
    doProcess(event);

    // inbox에 기록
    inboxRepository.save(new InboxEntry(event.getEventId(), event.getTopic()));
}
```

### 선택 이유

- Kafka의 At-Least-Once 특성상 중복 수신이 불가피
- Outbox 패턴의 retry로 인한 중복 발행 가능성 존재
- DB 레벨의 Unique Constraint로 확실한 중복 차단

### Outbox ↔ Inbox 대칭 구조

```
[Producer Service]                    [Consumer Service]

 비즈니스 로직                          이벤트 수신
     ↓                                     ↓
 도메인 데이터 저장                      inbox 중복 확인
     +                                     ↓
 outbox 테이블 저장                     비즈니스 로직 처리
     ↓                                     +
 Outbox Worker → Kafka →              inbox 테이블 저장
```

Producer는 Outbox로 "반드시 발행"을 보장하고,
Consumer는 Inbox로 "정확히 한 번 처리"를 보장한다.

---

## 4. (미채택 대안) DLT (Dead Letter Topic) — 최종 실패 처리

> 이 절은 **검토했으나 채택하지 않은 대안**의 개념 설명이다. 실제 최종 실패 격리는 Inbox `FAILED` 상태로 처리한다([구현 현황](#구현-현황--채택-inbox-수신처리-분리b-방식) 참고).

### 개념

`@RetryableTopic`의 모든 재시도가 실패한 메시지는
DLT(Dead Letter Topic)로 이동한다.

### 처리 전략

```java
@DltHandler
public void handleDlt(RoutineCompletedEvent event, @Header(KafkaHeaders.ORIGINAL_TOPIC) String topic) {
    log.error("DLT received - topic: {}, event: {}", topic, event);
    // 1. 알림 발송 (Slack, 이메일 등)
    // 2. 실패 이벤트 DB 저장 (수동 재처리용)
}
```

### DLT 메시지 처리 방침

| 처리 방식 | 설명 |
|---|---|
| 알림 | 운영자에게 Slack/이메일 알림 발송 |
| 기록 | 실패 이벤트를 DB에 저장하여 추적 |
| 수동 재처리 | 원인 분석 후 관리자가 수동으로 재처리 |

### 선택 이유

- 무한 재시도는 시스템 리소스를 낭비하고 장애를 확산시킬 수 있음
- 재시도 횟수를 제한하되, 실패 메시지를 유실하지 않고 격리
- 운영자가 원인을 파악하고 조치할 수 있는 구조 확보

---

## 구현 현황 — 채택: Inbox 수신·처리 분리(B 방식)

위 4가지는 설계 옵션이며, **실제 채택된 Consumer 복원력 전략은 Inbox B 방식(수신·처리 분리)** 하나로 수렴했다.
**처리 단계**에는 `@RetryableTopic`/DLT를 도입하지 않았고, 그 역할을 Inbox 상태 모델이 대신한다.
**수신 단계(Inbox 저장)** 에는 2026-12-09 개정(#235)으로 블로킹 백오프 + DLT를 붙였다 — `@RetryableTopic`은 여전히 쓰지 않는다.
아래 [개정](#개정-2026-12-09-235--수신-실패는-dlt로-격리한다) 절 참고.

### 왜 @RetryableTopic/DLT 대신 Inbox 스케줄러 재시도인가

| 관심사 | @RetryableTopic + DLT | 채택: Inbox + 스케줄러 |
|---|---|---|
| 재시도 저장소 | 별도 retry 토픽들(-retry-0/1/2) | `*_inbox` 단일 테이블 (`retry_count`) |
| 재시도 간격 | 지수 backoff (예: 1→2→4초) | **고정 폴링 주기** (backoff 없음) |
| Kafka 소비 결합 | 처리 실패가 retry 토픽 소비와 결합 | 수신 즉시 ACK → 처리와 분리 |
| 최종 실패 격리 | DLT 토픽 | Inbox `FAILED` 상태 (같은 테이블에서 조회·복구) |
| Outbox와 대칭 | 비대칭 | Outbox `PENDING` ↔ Inbox `RECEIVED` 재시도로 대칭 |

- Consumer는 이벤트를 `*_inbox`에 `RECEIVED`로 **저장만 하고 즉시 오프셋을 커밋**한다 → Kafka 소비가
  비즈니스 처리 지연·실패와 결합되지 않는다.
- 폴링 스케줄러가 `RECEIVED` 건을 **독립 트랜잭션**으로 처리하고, 실패 시 `retry_count`를 올리며 `RECEIVED`를
  유지해 재시도한다. `MAX_RETRY(5)` 초과 시에만 `FAILED`로 전이해 격리한다.
- **`FAILED` 상태가 DLT의 "최종 실패 격리·수동 복구" 역할을 대신한다.** 별도 토픽/컨슈머 없이 같은 테이블에서
  실패 건을 조회·모니터링·재처리할 수 있다.
- 재시도는 **고정 폴링 주기**(예: 5초)로 이뤄지며 **지수 backoff는 없다.** 일시적 장애는 폴링 주기 내 재시도로
  회복되고, 세밀한 backoff가 필요한 저수준 재시도가 생기면 그때 `@RetryableTopic` 부분 도입을 재검토한다.

### 서비스별 적용

| 서비스 | Consumer (저장 전용) | Scheduler (처리) | 소비 이벤트 | 수신 실패 격리 (#235) |
|---|---|---|---|---|
| routine-service | `ChallengeStartedConsumer` (#157) | `RoutineInboxScheduler` | `challenge.started` — #158이 `challenge.member.left`를 붙인다 | `KafkaConsumerErrorConfig` → `challenge.started-dlt` |
| challenge-service (#48) | `ChallengeRankingInboxConsumer` | `ChallengeInboxScheduler` | `challenge.member.joined`, `routine.execution.completed`, `routine.execution.cancelled` | `KafkaConsumerErrorConfig` → 각 `{토픽}-dlt` |

- 같은 서비스의 리스너는 Boot 기본 컨테이너 팩토리 하나를 쓰므로 **에러 핸들러도 하나를 공유한다.** 새 리스너(#158 등)는
  설정 없이 그대로 백오프 + DLT를 얻는다. DLT를 붙이면 안 되는 리스너(브로드캐스트 등)가 같은 서비스에 생기면 별도
  컨테이너 팩토리로 분리한다

- 멱등성(수신 중복 `message_id` UNIQUE, 처리 중복 UNIQUE/멱등 연산) 세부는 ADR-0013 참고.
- 스케줄러 멀티 인스턴스 중복 실행 방지는 ShedLock(Redis) — ADR-0033 참고.

> `@RetryableTopic`/DLT는 향후 "즉시 처리(A 방식)"가 필요한 저비용·무상태 Consumer가 생길 때 재검토할 수 있는
> 대안으로 남겨둔다. 현재 파이프라인은 처리 비용·실패 격리 요구가 커서 Inbox B 방식이 더 적합하다.

### 개정 (2026-12-09, #235) — 수신 실패는 DLT로 격리한다

Inbox B 방식은 **Inbox에 저장된 뒤**의 실패만 다룬다. 저장 자체가 실패하면 Inbox 행이 없어 스케줄러가 복구할 수 없다.
그런데 에러 핸들러를 따로 두지 않아 Spring Kafka 기본값(`FixedBackOff(0, 9)` — 지연 없이 10회 → 로그만 남기고
오프셋 커밋)이 적용됐고, **DB가 1~2초만 끊겨도 그 사이 받은 이벤트가 사라졌다.**

| 실패 | 처리 |
|---|---|
| 일시 장애(DB 연결 · 타임아웃) | 지수 백오프 1s → ×2 → 최대 30s, **6회**(대기 합계 61s). 블로킹 재시도라 순서를 지킨다. 예외 타입이 바뀌어도 횟수를 이어서 센다 |
| 형식 오류(깨진 JSON · 빈 본문 · `eventId` 누락 · `challengeId` 없이 랭킹 필드 키가 있는 완료/취소 이벤트) | `ErrorCode.INVALID_EVENT_MESSAGE`로 던지면 **재시도 없이** 격리 |
| 재시도 소진 · 형식 오류 | `DeadLetterPublishingRecoverer` → **`{원래 토픽}-dlt`**, 파티션 미지정(원래 키로 프로듀서가 선택). **DLT 발행이 성공해야만 원래 오프셋 커밋** |

- 구현: 서비스마다 `infrastructure/kafka/KafkaConsumerErrorConfig`(`DefaultErrorHandler` 빈 하나 — Boot가 기본 컨테이너 팩토리에 붙인다)
- 지표: `routinely.kafka.dlt`(`service` · `topic`) — DLT 발행이 성공한 뒤에만 센다
- 판정: `BusinessException.isCausedBy(예외, INVALID_EVENT_MESSAGE)` — 컨테이너가 감싼 원인 사슬을 따라간다
- **재시도 횟수는 예외 타입이 바뀌어도 이어서 센다**(`resetStateOnExceptionChange=false`). Spring Kafka 기본값은 같은 레코드에서
  예외 클래스가 바뀔 때마다 처음부터 다시 세서, DB 예외 두 종류가 번갈아 나면 DLT로 가지 않고 파티션이 계속 멈춘다
- `@RetryableTopic`(논블로킹)을 고르지 않은 이유: 첫 실패부터 같은 키의 순서가 깨지고 재시도 토픽 · 리스너가 늘어난다.
  저장만 하는 리스너의 실패는 대부분 DB 장애라 뒤 메시지도 어차피 저장할 수 없다
- 브로드캐스트 리스너(`chat.message.created`)는 여전히 DLT를 붙이지 않는다(ADR-0016)
- **DLT 헤더** — 원래 토픽 · 파티션 · 오프셋 · 예외 클래스 · 메시지는 붙이고 **스택 트레이스 헤더는 뺀다.** 레코드를 수 KB씩
  키우기 때문이다. 스택은 격리 시점의 `ERROR` 로그(`[DLT] 수신 메시지 격리`)에 남는다. **형식 오류는 예외** — 원인 사슬의
  Jackson 예외 메시지에 본문 조각이 들어가므로 격리 로그(`[DLT] 형식 오류 메시지 격리`)에 위치 · 길이와 원인 사슬의 클래스명,
  리스너가 쓴 고정 사유만 남기고 예외 객체와 키는 넘기지 않는다
- **형식 오류 로그** — 리스너는 토픽 · 파티션 · 오프셋 · 길이만 남긴다. **원문은 DLT에만 둔다** — 로그 보관 범위에 본문을
  퍼뜨리지 않기 위해서다. Jackson 예외 메시지에도 본문 조각이 들어가므로 리스너는 원인 예외를 찍지 않는다
- **발행 실패 로그** — Boot 기본 `LoggingProducerListener`는 전송 실패 시 키와 본문을 100자까지 남긴다. 서비스마다
  `KafkaProducerLogConfig`가 `includeContents=false` 리스너 빈을 두어 DLT · Outbox 발행 실패 로그 모두 토픽 · 예외만 남긴다.
  `KafkaTemplate`의 DEBUG · TRACE 로그는 리스너를 거치지 않고 레코드 전체를 찍으므로, 같은 설정이 `KafkaUtils` 레코드 포맷터를
  토픽 · 파티션만 남기게 바꾼다(정적 전역 — 로그 레벨과 무관하게 지킨다)
- **`challengeId` 없는 랭킹 이벤트** — 계약상 개인 이벤트는 랭킹 필드(`acceptedCount` · `reachedAt` · `revision`)를 **키째**
  생략한다. `challengeId`만 빠지고 랭킹 필드 **키**가 있으면(값이 `null`이어도) 개인 이벤트로 건너뛰지 않고 형식 오류로 격리한다.
  챌린지 이벤트의 `reachedAt`은 0회일 때 키는 있고 값이 `null`이라 값이 아니라 키의 존재로 본다
- **중복 키는 형식 오류** — 트리로 읽으면 중복 키의 마지막 값만 남아 앞선 값의 타입 오류(`"challengeId":"x","challengeId":null`)가
  가려지고 개인 이벤트로 건너뛰어진다. 발행 측은 Map으로 본문을 만들어 중복 키가 나올 수 없다
- **`eventId` 검사가 먼저** — 모든 토픽의 공통 필수값이라 개인 이벤트 판정보다 먼저 본다. 순서가 반대면 `eventId` 없는
  개인 이벤트 모양(`{}` 등)이 건너뛰어져 Inbox · DLT 어디에도 남지 않는다

**배포 전제 — DLT 토픽 생성 · 쓰기 권한 · 보존 기간**
- 브로커 자동 생성(`auto.create.topics.enable`)을 켜거나, `{토픽}-dlt`를 미리 만들고 서비스 계정에 쓰기 권한을 준다.
  원래 토픽도 지금은 자동 생성에 기대므로, 프로비저닝은 배포 환경을 정할 때 함께 정한다
- 토픽이 없거나 권한이 없으면 DLT 발행이 실패해 **원래 오프셋이 넘어가지 않고 같은 레코드를 계속 다시 읽는다** — 메시지는
  잃지 않지만 해당 파티션이 멈춘다
- **DLT 토픽의 보존 기간(`retention.ms`)은 원래 토픽 이상으로 둔다.** 원문은 로그에 남기지 않고 DLT에만 있으므로, 보존 기간이
  지나 지워지면 무엇이었는지도 알 수 없게 사라진다. 격리된 메시지는 이 기간 안에 확인하고 재투입한다(`routinely.kafka.dlt` 알람).
  자동 생성이면 원래 토픽과 같은 브로커 기본값을 받아 조건을 채우고, 원래 토픽만 늘릴 때는 DLT도 함께 늘린다

**제약**
- 백오프 동안 컨슈머 스레드가 잠든다 — 같은 스레드가 맡은 다른 파티션도 멈춘다. DB 시도가 매번 30s 타임아웃까지 가면
  DLT까지 약 4분 30초. 한 번의 대기 + 처리는 `max.poll.interval.ms`(기본 5분)보다 짧아야 한다
- 재시도 횟수는 컨슈머 메모리에 있어 리밸런싱되면 다시 센다. DLT 발행 뒤 원래 오프셋 커밋 전에 종료되면 **DLT에 같은
  메시지가 중복으로 들어갈 수 있다** — 재투입 시 Inbox `message_id` UNIQUE가 거른다
- DLT 재투입 대상은 **Inbox에 저장하지 못한 메시지**뿐이다. 이미 `FAILED`인 Inbox 행은 재투입해도 사전 조회에서 걸러져
  다시 처리되지 않는다 — 그 복구는 Inbox 쪽 절차다
- DLT로 빠진 메시지는 같은 키의 뒤 메시지보다 늦게 처리된다. 현재 랭킹은 `revision`으로 역순을 흡수한다. 선행 이벤트에
  의존하는 후속 처리가 생기면 이 선택(일시 장애 무한 재시도로 전환 등)을 다시 본다

---

## 전체 흐름 요약

```
[Producer Service]
  비즈니스 로직 + outbox 테이블 저장 (같은 트랜잭션)
       ↓
  Outbox Worker → Kafka publish (비동기)
       ↓
  Kafka Broker ACK 수신
       ↓ 성공                    ↓ 실패
  outbox 상태 SENT           outbox PENDING 유지 → 재시도
       ↓
[Kafka]
       ↓
[Consumer Service]  (Inbox 수신·처리 분리 — B 방식)
  1. 이벤트 수신 → inbox에 RECEIVED로 저장만 하고 즉시 오프셋 커밋
     (수신 중복은 message_id UNIQUE로 방어)
     저장 실패 → 백오프 재시도(6회) → 그래도 실패 · 형식 오류 → {토픽}-dlt 발행 후 오프셋 커밋 (#235)
  2. 폴링 스케줄러가 RECEIVED 건을 독립 트랜잭션으로 처리
  3. 처리 실패 시 → retry_count 증가, RECEIVED 유지 → 다음 폴링에서 재시도 (고정 주기)
  4. retry_count > MAX_RETRY(5) → FAILED로 격리 (같은 테이블에서 조회·수동 복구)
```

---

## Consequences

### Positive

- Producer-Consumer 양쪽 모두 이벤트 정합성 보장 (Outbox + Inbox)
- 일시적 장애에 대한 자동 복구 (Inbox 스케줄러 재시도 — `RECEIVED` 유지 후 재폴링)
- 중복 처리 방지로 데이터 정합성 확보 (Inbox `message_id` UNIQUE)
- 최종 실패 메시지 유실 방지 (Inbox `FAILED` 상태로 격리 — 같은 테이블에서 조회·복구)
- 수신과 처리를 분리해 Kafka 소비가 비즈니스 처리 지연·실패와 결합되지 않음 (Outbox와 대칭)

### Negative

- Consumer 서비스마다 inbox 테이블 관리 필요
- `FAILED` 건 모니터링·수동 재처리 운영 프로세스 필요 (DLT의 자동 알림과 달리 별도 구성해야 함)
- 재시도가 고정 폴링 주기라 지수 backoff가 없음 (세밀한 backoff가 필요하면 별도 고려)
- 이벤트에 반드시 고유한 event_id가 포함되어야 함

---

## Related ADRs

- [ADR-0012: Outbox 패턴 도입](adr-0012-outbox-pattern.md) — Producer 측 이벤트 발행 정합성
- [ADR-0013: 멱등성 전략](adr-0013-idempotency-strategy.md) — 시스템 전반 멱등성 원칙
- [ADR-0028: 이벤트 기반 집계](adr-0028-event-driven-summary-aggregation.md) — challenge-service #48 랭킹 Consumer 적용
- [ADR-0033: 스케줄러 분산 락](adr-0033-challenge-scheduler-distributed-lock.md) — Inbox 처리 스케줄러 중복 실행 방지
