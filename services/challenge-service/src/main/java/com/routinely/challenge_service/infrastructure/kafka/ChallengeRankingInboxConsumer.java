package com.routinely.challenge_service.infrastructure.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.challenge_service.application.event.ChallengeMemberJoinedEvent;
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

import static com.routinely.core.exception.ErrorCode.INVALID_EVENT_MESSAGE;

/**
 * 랭킹 집계용 이벤트 Consumer. (#48, ADR-0028)
 *
 * <p>세 토픽을 소비한다.
 * <ul>
 *     <li>{@code challenge.member.joined} — 멤버 참여 시 0회 랭킹 행을 만들기 위함</li>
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
 * <p>완료 · 취소 이벤트의 {@code challengeId}가 null이면 개인 루틴이라 건너뛴다. 계약상 개인 이벤트는 랭킹 필드
 * ({@code acceptedCount} · {@code reachedAt} · {@code revision})를 모두 생략한다. <b>{@code challengeId}만 빠지고
 * 랭킹 필드가 있으면</b> 발행 측 오류이므로 건너뛰지 않고 형식 오류로 격리한다 — 조용히 버리면 랭킹이 틀어진 채 남는다.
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

    private final ChallengeInboxRepository inboxRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @KafkaListener(
            topics = KafkaTopic.CHALLENGE_MEMBER_JOINED,
            groupId = "challenge-service.ranking.member.joined"
    )
    public void consumeMemberJoined(ConsumerRecord<String, String> record) {
        ChallengeMemberJoinedEvent payload = deserialize(record, ChallengeMemberJoinedEvent.class);
        store(payload.eventId(), KafkaTopic.CHALLENGE_MEMBER_JOINED, record, payload.challengeId());
    }

    @KafkaListener(
            topics = KafkaTopic.ROUTINE_EXECUTION_COMPLETED,
            groupId = "challenge-service.ranking.routine.execution.completed"
    )
    public void consumeRoutineExecutionCompleted(ConsumerRecord<String, String> record) {
        RoutineExecutionCompletedPayload payload = deserialize(record, RoutineExecutionCompletedPayload.class);
        if (isPersonal(payload, KafkaTopic.ROUTINE_EXECUTION_COMPLETED, record)) return;
        store(payload.eventId(), KafkaTopic.ROUTINE_EXECUTION_COMPLETED, record, payload.challengeId());
    }

    @KafkaListener(topics = KafkaTopic.ROUTINE_EXECUTION_CANCELLED,
            groupId = "challenge-service.ranking.routine.execution.cancelled")
    public void consumeRoutineExecutionCancelled(ConsumerRecord<String, String> record) {
        RoutineExecutionCompletedPayload payload = deserialize(record, RoutineExecutionCompletedPayload.class);
        if (isPersonal(payload, KafkaTopic.ROUTINE_EXECUTION_CANCELLED, record)) return;
        store(payload.eventId(), KafkaTopic.ROUTINE_EXECUTION_CANCELLED, record, payload.challengeId());
    }

    /**
     * 개인 루틴 이벤트면 true — 랭킹과 무관하니 건너뛴다.
     * {@code challengeId}가 없는데 랭킹 필드가 하나라도 있으면 계약 위반이라 형식 오류로 던진다(#235 리뷰 ⑨).
     */
    private boolean isPersonal(RoutineExecutionCompletedPayload payload, String eventType,
                               ConsumerRecord<String, String> record) {
        if (payload.challengeId() != null) {
            return false;
        }
        if (payload.acceptedCount() != null || payload.reachedAt() != null || payload.revision() != null) {
            logInvalid("challengeId 없이 랭킹 필드가 있어", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE,
                    "%s 이벤트에 challengeId 없이 랭킹 필드가 있습니다.".formatted(eventType));
        }
        return true;
    }

    private void store(String messageId, String eventType, ConsumerRecord<String, String> record, Long challengeId) {
        // 멱등성 키가 없으면 Inbox 행을 만들 수 없다 — null은 NOT NULL 위반으로 재시도만 반복하고, 공백은 그대로 저장된다.
        if (messageId == null || messageId.isBlank()) {
            logInvalid("eventId가 없어", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE, "%s 이벤트에 eventId가 없습니다.".formatted(eventType));
        }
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

    /** 로그에는 위치와 길이만 남긴다. 원문은 DLT에 남는다. */
    private <T> T deserialize(ConsumerRecord<String, String> record, Class<T> type) {
        String eventType = record.topic();
        String message = record.value();
        T payload = null;
        if (message != null) {
            try {
                payload = objectMapper.readValue(message, type);
            } catch (JsonProcessingException e) {
                logInvalid("역직렬화 실패로", record);
                throw new BusinessException(INVALID_EVENT_MESSAGE,
                        "%s 이벤트 역직렬화에 실패했습니다.".formatted(eventType), e);
            }
        }
        if (payload == null) {
            // 값이 없는 레코드(tombstone)이거나 본문이 JSON null이면 readValue 없이 / 예외 없이 null이 된다
            logInvalid("본문이 비어", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE, "%s 이벤트 본문이 비어 있습니다.".formatted(eventType));
        }
        return payload;
    }

    private static void logInvalid(String reason, ConsumerRecord<String, String> record) {
        log.error("[Inbox] {} 저장할 수 없는 메시지 - topic: {}, partition: {}, offset: {}, length: {}",
                reason, record.topic(), record.partition(), record.offset(),
                record.value() == null ? 0 : record.value().length());
    }
}
