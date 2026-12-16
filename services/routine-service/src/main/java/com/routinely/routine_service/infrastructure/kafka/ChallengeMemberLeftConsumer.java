package com.routinely.routine_service.infrastructure.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.core.constant.KafkaTopics;
import com.routinely.core.exception.BusinessException;
import com.routinely.routine_service.application.challenge.ChallengeMemberLeftPayload;
import com.routinely.routine_service.application.challenge.ChallengeMemberLeftPayload.ChallengeStatus;
import com.routinely.routine_service.domain.inbox.RoutineInbox;
import com.routinely.routine_service.domain.inbox.RoutineInboxRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Arrays;

import static com.routinely.core.exception.ErrorCode.INVALID_EVENT_MESSAGE;

/**
 * {@code challenge.member.left} 이벤트 Consumer. (#158, event-spec.md §5)
 *
 * <p>Inbox 패턴(ADR-0013/0014)에 따라 수신 메시지를 routine_inbox에 RECEIVED 상태로 <b>원문 그대로</b> 저장하고
 * 즉시 ACK한다. 루틴 비활성화는 {@code RoutineInboxScheduler} → {@code ChallengeMemberLeftHandler}가 한다.
 * {@code aggregate_id}는 {@code challengeId}다 — {@code challenge.started}와 같은 집합체다.
 *
 * <p>형식 오류({@code INVALID_EVENT_MESSAGE} → {@code challenge.member.left-dlt}, #235)로 던지는 경우:
 * <ul>
 *     <li>본문에 U+0000(NUL) · 짝 없는 서로게이트 · 정수가 아닌 숫자가 있다 — jsonb가 거절하거나 처리 단계에서 다시 읽지 못한다
 *         ({@link JsonbText})</li>
 *     <li>JSON 객체로 읽을 수 없거나 <b>중복 키</b>가 있다(ADR-0014) — 트리는 마지막 값만 남겨
 *         {@code "challengeStatus":"ACTIVE","challengeStatus":"WAITING"}이 WAITING(no-op)으로 바뀐다</li>
 *     <li>{@code eventId}가 없다 — Inbox 행을 만들 수 없다</li>
 *     <li>{@code challengeId} · {@code userId}가 정수 노드가 아니다 — Jackson 기본값은 {@code 200.9}를 {@code 200}으로
 *         자르고, 문자열은 처리 단계에서 실패해 원인 예외(본문 조각 포함)가 스케줄러 로그에 남는다(#158 리뷰 R1)</li>
 *     <li>그 밖의 필드 타입이 페이로드와 맞지 않는다 — 처리 단계의 역직렬화 실패를 여기서 먼저 걸러낸다</li>
 *     <li><b>{@code challengeStatus}가 없거나 {@code WAITING · ACTIVE · ENDED}가 아니다</b>(결정 1-3) — 판정의 근거가 없다.
 *         이 소비 그룹은 커밋된 오프셋이 없으면 토픽 처음부터 읽으므로, 필드가 생기기 전의 옛 {@code left}가 여기로 온다.
 *         {@code ACTIVE}로 간주하면 시작 전 탈퇴가 재참여 멤버의 루틴을 끌 수 있어 추측하지 않고 격리한다.</li>
 * </ul>
 * 형식이 맞으면 처리 단계에서는 형식 오류가 나지 않는다 — 처리 실패는 루틴 미생성 같은 상태 문제뿐이고 Inbox 재시도로 간다.
 * {@code ERROR} 로그에는 토픽 · 파티션 · 오프셋 · 길이만 남기고 원문 · 원인 예외는 찍지 않는다(원문은 DLT에 남는다).
 *
 * <p>멱등성은 {@link ChallengeStartedConsumer}와 같이 두 단계다 — {@code existsByMessageId} 사전 조회와
 * UNIQUE(message_id) 위반 시 재조회 후 무시.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChallengeMemberLeftConsumer {

    private static final String AGGREGATE_TYPE_CHALLENGE = "CHALLENGE";

    /** {@code routine_inbox.message_id} 컬럼 길이(V1__init.sql). */
    private static final int MAX_MESSAGE_ID_LENGTH = 100;

    private final RoutineInboxRepository inboxRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @KafkaListener(
            topics = KafkaTopics.CHALLENGE_MEMBER_LEFT,
            groupId = "routine-service.challenge.member.left"
    )
    public void consume(ConsumerRecord<String, String> record) {
        String message = record.value();
        ChallengeMemberLeftPayload payload = readPayload(record);

        if (inboxRepository.existsByMessageId(payload.eventId())) {
            log.info("[Inbox] 중복 수신 무시 - messageId: {}, eventType: {}, challengeId: {}",
                    payload.eventId(), KafkaTopics.CHALLENGE_MEMBER_LEFT, payload.challengeId());
            return;
        }

        try {
            inboxRepository.save(RoutineInbox.received(payload.eventId(), KafkaTopics.CHALLENGE_MEMBER_LEFT,
                    message, AGGREGATE_TYPE_CHALLENGE, payload.challengeId(), LocalDateTime.now(clock)));
            log.info("[Inbox] 수신 저장 - messageId: {}, eventType: {}, challengeId: {}",
                    payload.eventId(), KafkaTopics.CHALLENGE_MEMBER_LEFT, payload.challengeId());
        } catch (DataIntegrityViolationException e) {
            if (!inboxRepository.existsByMessageId(payload.eventId())) {
                throw e;
            }
            log.info("[Inbox] 동시 수신으로 인한 중복 저장 무시 - messageId: {}, eventType: {}",
                    payload.eventId(), KafkaTopics.CHALLENGE_MEMBER_LEFT);
        }
    }

    private ChallengeMemberLeftPayload readPayload(ConsumerRecord<String, String> record) {
        JsonNode tree = readTree(record);
        // 멱등성 키다 — 101자 이상은 message_id(VARCHAR(100)) 저장에서 거절돼 저장 장애용 재시도를 탄다.
        // VARCHAR는 문자(코드 포인트) 수로 센다 — String.length()는 이모지 하나를 2로 센다
        if (!isText(tree.get("eventId")) || codePoints(tree.get("eventId").textValue()) > MAX_MESSAGE_ID_LENGTH) {
            logInvalid("eventId가 없거나 형식이 맞지 않아", record);
            throw invalid("eventId가 없거나 형식이 맞지 않습니다.");
        }
        if (!isLong(tree.get("challengeId")) || !isLong(tree.get("userId"))) {
            logInvalid("challengeId · userId가 정수가 아니어서", record);
            throw invalid("challengeId · userId가 정수가 아닙니다.");
        }
        JsonNode status = tree.get("challengeStatus");
        if (status == null || !status.isTextual() || !isKnownStatus(status.textValue())) {
            logInvalid("challengeStatus가 없거나 알 수 없는 값이어서", record);
            throw invalid("challengeStatus가 없거나 알 수 없는 값입니다.");
        }
        // 판정에 쓰지 않지만 계약의 필수 문자열이다 — treeToValue는 숫자 · 불리언도 문자열로 바꿔 받는다
        if (!isText(tree.get("reason")) || !isText(tree.get("occurredAt"))) {
            logInvalid("reason · occurredAt이 문자열이 아니어서", record);
            throw invalid("reason · occurredAt이 문자열이 아닙니다.");
        }
        try {
            return objectMapper.treeToValue(tree, ChallengeMemberLeftPayload.class);
        } catch (JsonProcessingException e) {
            logInvalid("필드 타입이 맞지 않아", record);
            throw new BusinessException(INVALID_EVENT_MESSAGE,
                    "%s 이벤트 역직렬화에 실패했습니다.".formatted(KafkaTopics.CHALLENGE_MEMBER_LEFT), e);
        }
    }

    /** 중복 키는 형식 오류다(ADR-0014). 객체가 아니면(값 없음 · JSON null · 배열 · 원시값) 형식 오류다. */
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
                        "%s 이벤트 역직렬화에 실패했습니다.".formatted(KafkaTopics.CHALLENGE_MEMBER_LEFT), e);
            }
        }
        if (tree == null || !tree.isObject()) {
            logInvalid("본문이 JSON 객체가 아니어서", record);
            throw invalid("본문이 JSON 객체가 아닙니다.");
        }
        if (!JsonbText.storable(tree)) {
            logInvalid("저장할 수 없는 값(NUL · 짝 없는 서로게이트 · 정수가 아닌 숫자)이 있어", record);
            throw invalid("본문에 저장할 수 없는 값(NUL · 짝 없는 서로게이트 · 정수가 아닌 숫자)이 있습니다.");
        }
        return tree;
    }

    private static boolean isText(JsonNode node) {
        return node != null && node.isTextual() && !node.textValue().isBlank();
    }

    private static int codePoints(String text) {
        return text.codePointCount(0, text.length());
    }

    private static boolean isLong(JsonNode node) {
        return node != null && node.isIntegralNumber() && node.canConvertToLong();
    }

    private static boolean isKnownStatus(String status) {
        return status != null && Arrays.stream(ChallengeStatus.values()).anyMatch(s -> s.name().equals(status));
    }

    private static BusinessException invalid(String reason) {
        return new BusinessException(INVALID_EVENT_MESSAGE,
                "%s 이벤트 %s".formatted(KafkaTopics.CHALLENGE_MEMBER_LEFT, reason));
    }

    private static void logInvalid(String reason, ConsumerRecord<String, String> record) {
        log.error("[Inbox] {} 저장할 수 없는 메시지 - topic: {}, partition: {}, offset: {}, length: {}",
                reason, record.topic(), record.partition(), record.offset(),
                record.value() == null ? 0 : record.value().length());
    }
}
