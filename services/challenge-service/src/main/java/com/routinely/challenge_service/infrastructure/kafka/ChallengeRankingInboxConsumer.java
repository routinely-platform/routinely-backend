package com.routinely.challenge_service.infrastructure.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.challenge_service.application.event.ChallengeMemberJoinedEvent;
import com.routinely.challenge_service.application.event.ChallengeMemberLeftEvent;
import com.routinely.challenge_service.application.routine.RoutineExecutionCompletedPayload;
import com.routinely.challenge_service.domain.inbox.ChallengeInbox;
import com.routinely.challenge_service.domain.inbox.ChallengeInboxRepository;
import com.routinely.core.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import static com.routinely.core.exception.ErrorCode.INVALID_EVENT_MESSAGE;

/**
 * 랭킹 집계용 이벤트 Consumer. (#48, ADR-0028)
 *
 * <p>네 토픽을 소비한다.
 * <ul>
 *     <li>{@code challenge.member.joined} — 멤버 참여 시 0회 랭킹 행을 만들고, 재참여면 기존 점수를 ZSET에 복원하기 위함</li>
 *     <li>{@code challenge.member.left} — 탈퇴 멤버를 ZSET에서 빼기 위함(summary는 남긴다, #158)</li>
 *     <li>{@code routine.execution.completed} — 인정 횟수 갱신을 위함 (routine-service #61 발행)</li>
 *     <li>{@code routine.execution.cancelled} — 취소 후 재계산한 인정 횟수 반영</li>
 * </ul>
 *
 * <p>Inbox 패턴(ADR-0013/0014)에 따라 수신 메시지를 challenge_inbox에 RECEIVED 상태로 저장만 하고 즉시 ACK한다.
 * summary UPSERT·ZSET 갱신 등 후속 처리는 {@code ChallengeInboxScheduler}가 수행하므로,
 * Kafka 소비가 처리 지연·실패와 결합되지 않는다.
 *
 * <p>⚠️ <b>JSON으로 읽을 수 없거나 {@code eventId}가 없는(공백 포함) 메시지</b>는 Inbox 행을 만들 수 없다.
 * {@code INVALID_EVENT_MESSAGE}로 던지면 에러 핸들러가 재시도 없이 {@code {토픽}-dlt}로 보낸다(#235,
 * {@link KafkaConsumerErrorConfig}). {@code ERROR} 로그에는 토픽 · 파티션 · 오프셋 · 길이만 남기고
 * <b>원문은 DLT에만 둔다.</b> Jackson 예외 메시지에도 본문 일부가 들어가므로 원인 예외는 여기서 찍지 않는다.
 *
 * <p>{@code eventId}는 모든 토픽의 공통 필수값이라 <b>개인 이벤트 판정보다 먼저</b> 본다 — 개인 이벤트로 건너뛰는 경로로
 * {@code eventId} 없는 원문이 Inbox · DLT 어디에도 남지 않고 사라지지 않게 한다.
 *
 * <p>완료 · 취소 이벤트의 {@code challengeId}가 null이면 개인 루틴이라 건너뛴다. 계약상 개인 이벤트는 랭킹 필드
 * ({@code acceptedCount} · {@code reachedAt} · {@code revision})를 <b>키째</b> 생략한다. <b>{@code challengeId}만 빠지고
 * 랭킹 필드 키가 있으면</b>(값이 {@code null}이어도) 발행 측 오류이므로 건너뛰지 않고 형식 오류로 격리한다 —
 * 조용히 버리면 랭킹이 틀어진 채 남는다. 챌린지 이벤트의 {@code reachedAt}은 0회일 때 키는 있고 값이 {@code null}이라,
 * 값이 아니라 키의 존재로 판정한다.
 *
 * <p>멱등성은 두 단계로 보장한다.
 * <ol>
 *     <li>일반적인 중복 수신은 {@code existsByMessageId} 사전 조회로 거른다.</li>
 *     <li>동시 수신 race로 저장 시점에 UNIQUE(message_id)가 위반되면
 *         {@link DataIntegrityViolationException}을 잡아 무시 후 ACK한다.</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChallengeRankingInboxConsumer {

    private static final String AGGREGATE_TYPE_CHALLENGE = "CHALLENGE";
    /** 챌린지 루틴 이벤트에만 실리는 랭킹 스냅샷 필드. 개인 이벤트는 키째 생략한다(event-spec). */
    private static final List<String> RANKING_FIELDS = List.of("acceptedCount", "reachedAt", "revision");

    /** {@code challenge_inbox.message_id} 컬럼 길이(V1__init.sql). */
    private static final int MAX_MESSAGE_ID_LENGTH = 100;

    private final ChallengeInboxRepository inboxRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @KafkaListener(
            topics = KafkaTopic.CHALLENGE_MEMBER_JOINED,
            groupId = "challenge-service.ranking.member.joined"
    )
    public void consumeMemberJoined(ConsumerRecord<String, String> record) {
        ChallengeMemberJoinedEvent payload = convert(readTree(record), ChallengeMemberJoinedEvent.class, record);
        requireEventId(payload.eventId(), KafkaTopic.CHALLENGE_MEMBER_JOINED, record);
        store(payload.eventId(), KafkaTopic.CHALLENGE_MEMBER_JOINED, record, payload.challengeId());
    }

    @KafkaListener(
            topics = KafkaTopic.CHALLENGE_MEMBER_LEFT,
            groupId = "challenge-service.ranking.member.left"
    )
    public void consumeMemberLeft(ConsumerRecord<String, String> record) {
        JsonNode tree = readTree(record);
        // 멱등성 키다 — DTO로 바꾸면 숫자 123도 "123"이 되고, 101자 이상은 저장에서 거절돼 저장 장애용 재시도를 탄다
        if (!isMessageId(tree.get("eventId"))) {
            logInvalid("eventId가 없거나 형식이 맞지 않아", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE,
                    "%s 이벤트의 eventId가 없거나 형식이 맞지 않습니다.".formatted(KafkaTopic.CHALLENGE_MEMBER_LEFT));
        }
        // ZREM 대상 ID다 — Jackson 기본값은 200.9 · "200"을 200으로 바꿔 받으므로 정수 노드만 허용한다
        if (!isLong(tree.get("challengeId")) || !isLong(tree.get("userId"))) {
            logInvalid("challengeId · userId가 정수가 아니어서", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE,
                    "%s 이벤트의 challengeId · userId가 정수가 아닙니다.".formatted(KafkaTopic.CHALLENGE_MEMBER_LEFT));
        }
        ChallengeMemberLeftEvent payload = convert(tree, ChallengeMemberLeftEvent.class, record);
        requireEventId(payload.eventId(), KafkaTopic.CHALLENGE_MEMBER_LEFT, record);
        store(payload.eventId(), KafkaTopic.CHALLENGE_MEMBER_LEFT, record, payload.challengeId());
    }

    @KafkaListener(
            topics = KafkaTopic.ROUTINE_EXECUTION_COMPLETED,
            groupId = "challenge-service.ranking.routine.execution.completed"
    )
    public void consumeRoutineExecutionCompleted(ConsumerRecord<String, String> record) {
        consumeExecution(record, KafkaTopic.ROUTINE_EXECUTION_COMPLETED);
    }

    @KafkaListener(topics = KafkaTopic.ROUTINE_EXECUTION_CANCELLED,
            groupId = "challenge-service.ranking.routine.execution.cancelled")
    public void consumeRoutineExecutionCancelled(ConsumerRecord<String, String> record) {
        consumeExecution(record, KafkaTopic.ROUTINE_EXECUTION_CANCELLED);
    }

    /** 완료 · 취소 공통 — eventId 검사 → 개인 이벤트 판정 → 저장 순서다. */
    private void consumeExecution(ConsumerRecord<String, String> record, String eventType) {
        JsonNode tree = readTree(record);
        RoutineExecutionCompletedPayload payload = convert(tree, RoutineExecutionCompletedPayload.class, record);
        requireEventId(payload.eventId(), eventType, record);
        if (isPersonal(payload, tree, eventType, record)) return;
        store(payload.eventId(), eventType, record, payload.challengeId());
    }

    /**
     * 개인 루틴 이벤트면 true — 랭킹과 무관하니 건너뛴다.
     * {@code challengeId}가 없는데 랭킹 필드 키가 하나라도 있으면(값이 {@code null}이어도) 계약 위반이라
     * 형식 오류로 던진다(#235 리뷰 ⑨).
     */
    private boolean isPersonal(RoutineExecutionCompletedPayload payload, JsonNode tree, String eventType,
                               ConsumerRecord<String, String> record) {
        if (payload.challengeId() != null) {
            return false;
        }
        if (RANKING_FIELDS.stream().anyMatch(tree::has)) {
            logInvalid("challengeId 없이 랭킹 필드가 있어", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE,
                    "%s 이벤트에 challengeId 없이 랭킹 필드가 있습니다.".formatted(eventType));
        }
        return true;
    }

    /**
     * 멱등성 키가 없으면 Inbox 행을 만들 수 없다 — null은 NOT NULL 위반으로 재시도만 반복하고, 공백은 그대로 저장된다.
     * 모든 토픽의 공통 필수값이라 개인 이벤트 판정보다 먼저 본다.
     */
    private static void requireEventId(String eventId, String eventType, ConsumerRecord<String, String> record) {
        if (eventId == null || eventId.isBlank()) {
            logInvalid("eventId가 없어", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE, "%s 이벤트에 eventId가 없습니다.".formatted(eventType));
        }
    }

    private void store(String messageId, String eventType, ConsumerRecord<String, String> record, Long challengeId) {
        String message = record.value();

        // 1차 멱등성: 일반적인 중복 수신은 사전 조회로 거른다.
        if (inboxRepository.existsByMessageId(messageId)) {
            log.info("[Inbox] 중복 수신 무시 - messageId: {}, eventType: {}, challengeId: {}",
                    messageId, eventType, challengeId);
            return;
        }

        // 2차 멱등성: 동시 수신 race로 저장 시점에 UNIQUE(message_id)가 위반되면 무시하고 ACK한다.
        try {
            inboxRepository.save(ChallengeInbox.received(
                    messageId, eventType, message, AGGREGATE_TYPE_CHALLENGE, challengeId, LocalDateTime.now(clock)));
            log.info("[Inbox] 수신 저장 - messageId: {}, eventType: {}, challengeId: {}",
                    messageId, eventType, challengeId);
        } catch (DataIntegrityViolationException e) {
            if (!inboxRepository.existsByMessageId(messageId)) {
                throw e;
            }
            log.info("[Inbox] 동시 수신으로 인한 중복 저장 무시 - messageId: {}, eventType: {}",
                    messageId, eventType);
        }
    }

    /**
     * 본문을 트리로 읽는다. 로그에는 위치와 길이만 남긴다 — 원문은 DLT에 남는다.
     *
     * <p><b>중복 키는 형식 오류다.</b> 트리는 중복 키의 마지막 값만 남겨, 앞선 값의 타입 오류
     * ({@code "challengeId":"x","challengeId":null})를 가리고 개인 이벤트로 건너뛰게 만든다.
     * 발행 측은 Map으로 본문을 만들어 중복 키가 나올 수 없다.
     */
    private JsonNode readTree(ConsumerRecord<String, String> record) {
        String message = record.value();
        JsonNode tree = null;
        if (message != null) {
            try {
                tree = objectMapper.reader()
                        .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                        // 첫 값 뒤에 남은 토큰도 형식 오류다 — readTree는 첫 값만 읽고, 원문은 jsonb 저장에서 거절돼 재시도로 빠진다
                        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .readTree(message);
            } catch (JsonProcessingException e) {
                logInvalid("역직렬화 실패로", record);
                throw new BusinessException(INVALID_EVENT_MESSAGE,
                        "%s 이벤트 역직렬화에 실패했습니다.".formatted(record.topic()), e);
            }
        }
        if (tree == null || tree.isNull() || tree.isMissingNode()) {
            // 값이 없는 레코드(tombstone) · 빈 문자열 · 본문이 JSON null
            logInvalid("본문이 비어", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE, "%s 이벤트 본문이 비어 있습니다.".formatted(record.topic()));
        }
        // 원문은 Inbox payload(jsonb)에 그대로 들어간다 — jsonb가 거절하는 문자는 재시도로 복구되지 않는다
        if (!JsonbText.storable(tree)) {
            logInvalid("저장할 수 없는 값(NUL · 짝 없는 서로게이트 · 정수가 아닌 숫자)이 있어", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE,
                    "%s 이벤트 본문에 저장할 수 없는 값(NUL · 짝 없는 서로게이트 · 정수가 아닌 숫자)이 있습니다.".formatted(record.topic()));
        }
        return tree;
    }

    /** 객체가 아니거나 필드 타입이 맞지 않으면 형식 오류다. */
    private <T> T convert(JsonNode tree, Class<T> type, ConsumerRecord<String, String> record) {
        try {
            return objectMapper.treeToValue(tree, type);
        } catch (JsonProcessingException e) {
            logInvalid("역직렬화 실패로", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE,
                    "%s 이벤트 역직렬화에 실패했습니다.".formatted(record.topic()), e);
        }
    }

    /**
     * 공백 아닌 문자열이고 {@code challenge_inbox.message_id}({@code VARCHAR(100)})에 들어가는 길이.
     * VARCHAR는 문자(코드 포인트) 수로 센다 — {@code String.length()}는 이모지 하나를 2로 센다.
     */
    private static boolean isMessageId(JsonNode node) {
        if (node == null || !node.isTextual() || node.textValue().isBlank()) {
            return false;
        }
        String text = node.textValue();
        return text.codePointCount(0, text.length()) <= MAX_MESSAGE_ID_LENGTH;
    }

    private static boolean isLong(JsonNode node) {
        return node != null && node.isIntegralNumber() && node.canConvertToLong();
    }

    private static void logInvalid(String reason, ConsumerRecord<String, String> record) {
        log.error("[Inbox] {} 저장할 수 없는 메시지 - topic: {}, partition: {}, offset: {}, length: {}",
                reason, record.topic(), record.partition(), record.offset(),
                record.value() == null ? 0 : record.value().length());
    }
}
