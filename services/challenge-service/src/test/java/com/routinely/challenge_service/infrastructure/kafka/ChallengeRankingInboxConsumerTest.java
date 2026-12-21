package com.routinely.challenge_service.infrastructure.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.challenge_service.domain.inbox.ChallengeInbox;
import com.routinely.challenge_service.domain.inbox.ChallengeInboxRepository;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.time.RoutinelyClocks;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("루틴 랭킹 이벤트 수신")
class ChallengeRankingInboxConsumerTest {
    private static final Clock CLOCK =
            RoutinelyClocks.micros(Clock.fixed(Instant.parse("2026-09-23T00:00:00.123456789Z"), ZoneId.of("Asia/Seoul")));
    private final ChallengeInboxRepository repository = mock(ChallengeInboxRepository.class);
    // 운영 매퍼(Spring Boot 기본)처럼 모르는 필드를 무시한다 — 기본 ObjectMapper는 모르는 필드를 거절해 트리 검사의 누락을 가린다
    private final ChallengeRankingInboxConsumer consumer = new ChallengeRankingInboxConsumer(repository,
            new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false), CLOCK);
    private static final String EVENT = """
            {"eventId":"event-1","occurredAt":"2026-09-23T00:00:00Z","routineId":10,
            "executionId":100,"execDate":"2026-09-20","challengeId":5,"userId":7,"acceptedCount":3,"reachedAt":"2026-09-20T00:00:00Z","revision":42}
            """;

    @Test @DisplayName("취소 이벤트를 같은 Inbox 경로에 저장하고 중복 eventId는 건너뛴다")
    void consumeCancelled_storesOnce() {
        when(repository.existsByMessageId("event-1")).thenReturn(false, true);
        consumer.consumeRoutineExecutionCancelled(cancelled(EVENT));
        consumer.consumeRoutineExecutionCancelled(cancelled(EVENT));
        var captor = ArgumentCaptor.forClass(ChallengeInbox.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getEventType()).isEqualTo("routine.execution.cancelled");
        assertThat(captor.getValue().getPayload()).isEqualTo(EVENT);
        // 수신 시각은 주입된 Clock에서 마이크로초로 만든다(#213)
        assertThat(captor.getValue().getReceivedAt()).isEqualTo(LocalDateTime.parse("2026-09-23T09:00:00.123456"));
    }

    @Test @DisplayName("탈퇴 이벤트를 랭킹 Inbox에 challenge 집합체로 저장한다")
    void consumeMemberLeft_stores() {
        String left = """
                {"eventId":"left-1","occurredAt":"2026-09-23T00:00:00Z","challengeId":5,"userId":7,
                 "reason":"LEFT","challengeStatus":"ACTIVE"}""";
        consumer.consumeMemberLeft(new ConsumerRecord<>("challenge.member.left", 0, 0L, "5", left));
        var captor = ArgumentCaptor.forClass(ChallengeInbox.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getMessageId()).isEqualTo("left-1");
        assertThat(captor.getValue().getEventType()).isEqualTo("challenge.member.left");
        assertThat(captor.getValue().getAggregateId()).isEqualTo(5L);
    }

    @ParameterizedTest(name = "{index}")
    @ValueSource(strings = {
            // #159 이전 — 두 키가 없다
            "{\"eventId\":\"evt-left\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            // 승계 없음 — null
            "{\"eventId\":\"evt-left\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\",\"newLeaderUserId\":null,\"challengeName\":\"저녁 러닝\"}",
            // 승계 있음 — 값
            "{\"eventId\":\"evt-left\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\",\"newLeaderUserId\":201,\"challengeName\":\"저녁 러닝\"}"
    })
    @DisplayName("left의 newLeaderUserId · challengeName이 없거나 null이거나 값이어도 그대로 저장한다(#159)")
    void consumeMemberLeft_leaderSuccessionFields_oldNullOrValue_stored(String message) {
        consumer.consumeMemberLeft(new ConsumerRecord<>("challenge.member.left", 0, 0L, "5", message));

        ArgumentCaptor<ChallengeInbox> captor = ArgumentCaptor.forClass(ChallengeInbox.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).isEqualTo(message);
    }

    @Test @DisplayName("eventId가 없는 탈퇴 이벤트는 형식 오류로 던진다")
    void consumeMemberLeft_missingEventId_throwsInvalidMessage() {
        var record = new ConsumerRecord<>("challenge.member.left", 0, 0L, "5",
                "{\"challengeId\":5,\"userId\":7,\"challengeStatus\":\"ACTIVE\"}");
        assertThatThrownBy(() -> consumer.consumeMemberLeft(record))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE));
        verifyNoInteractions(repository);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":200.9,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":\"200\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5.9,\"userId\":200,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":\"5\",\"userId\":200,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"userId\":200,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":9223372036854775808,\"challengeStatus\":\"ACTIVE\"}"
    })
    @DisplayName("탈퇴 이벤트의 challengeId · userId가 정수 노드가 아니면 바꿔 받지 않고 형식 오류로 던진다")
    void consumeMemberLeft_nonIntegralId_throwsInvalidMessage(String message) {
        var record = new ConsumerRecord<>("challenge.member.left", 0, 0L, "5", message);
        assertThatThrownBy(() -> consumer.consumeMemberLeft(record))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE));
        verifyNoInteractions(repository);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"eventId\":123,\"challengeId\":5,\"userId\":200,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"challengeId\":5,\"userId\":200,\"challengeStatus\":\"ACTIVE\"}"
    })
    @DisplayName("탈퇴 이벤트의 eventId가 숫자이거나 message_id 길이(100)를 넘으면 저장하지 않고 형식 오류로 던진다")
    void consumeMemberLeft_invalidEventId_throwsInvalidMessage(String message) {
        var record = new ConsumerRecord<>("challenge.member.left", 0, 0L, "5", message);
        assertThatThrownBy(() -> consumer.consumeMemberLeft(record))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE));
        verifyNoInteractions(repository);
    }

    @Test @DisplayName("탈퇴 이벤트의 eventId가 정확히 100자면 저장한다")
    void consumeMemberLeft_eventIdAtLimit_stores() {
        String id = "a".repeat(100);
        String left = "{\"eventId\":\"" + id + "\",\"challengeId\":5,\"userId\":7,\"challengeStatus\":\"ACTIVE\"}";
        consumer.consumeMemberLeft(new ConsumerRecord<>("challenge.member.left", 0, 0L, "5", left));
        var captor = ArgumentCaptor.forClass(ChallengeInbox.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getMessageId()).isEqualTo(id);
    }

    @Test @DisplayName("첫 JSON 값 뒤에 토큰이 남으면 저장을 시도하지 않고 형식 오류로 던진다")
    void consume_trailingTokens_throwsInvalidMessage() {
        String left = """
                {"eventId":"left-1","occurredAt":"2026-09-23T00:00:00Z","challengeId":5,"userId":7,
                 "reason":"LEFT","challengeStatus":"ACTIVE"}{}""";
        assertThatThrownBy(() -> consumer.consumeMemberLeft(
                new ConsumerRecord<>("challenge.member.left", 0, 0L, "5", left)))
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCompleted(completed(EVENT + " trailing")))
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        verifyNoInteractions(repository);
    }

    @Test @DisplayName("탈퇴 이벤트의 long 범위를 넘는 userId는 DTO 변환 전에 정수 검사에서 거절한다")
    void consumeMemberLeft_idOutOfLongRange_rejectedByIdCheck() {
        var record = new ConsumerRecord<>("challenge.member.left", 0, 0L, "5",
                "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":9223372036854775808,\"challengeStatus\":\"ACTIVE\"}");
        // 변환 단계도 같은 오류 코드로 거절하므로, 범위 검사가 빠진 것을 메시지로 구별한다
        assertThatThrownBy(() -> consumer.consumeMemberLeft(record))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
                    assertThat(e.getMessage()).contains("정수가 아닙니다");
                });
        verifyNoInteractions(repository);
    }

    @Test @DisplayName("탈퇴 이벤트의 eventId 길이는 코드 포인트로 센다 — 이모지 100자는 저장하고 101자는 형식 오류로 던진다")
    void consumeMemberLeft_eventIdLength_countsCodePoints() {
        String hundred = "\uD83D\uDE00".repeat(100);
        String left = "{\"eventId\":\"%s\",\"challengeId\":5,\"userId\":7,\"challengeStatus\":\"ACTIVE\"}";
        consumer.consumeMemberLeft(new ConsumerRecord<>("challenge.member.left", 0, 0L, "5", left.formatted(hundred)));
        var captor = ArgumentCaptor.forClass(ChallengeInbox.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getMessageId()).isEqualTo(hundred);

        assertThatThrownBy(() -> consumer.consumeMemberLeft(new ConsumerRecord<>(
                "challenge.member.left", 0, 0L, "5", left.formatted(hundred + "\uD83D\uDE00"))))
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
    }

    // jsonb는 문자열 · 키 안의 U+0000 이스케이프와 짝 없는 서로게이트, 범위를 넘는 숫자를 거절한다 — 저장 장애 재시도로 보내지 않는다.
    // 1e1000은 저장되지만 1,001자리로 돌아와 처리 단계에서 다시 읽지 못한다
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":7,\"reason\":\"LEFT\\u0000\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":7,\"reason\":\"LEFT\\ud800\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":7,\"reason\":\"\\udc00LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":7,\"\\u0000\":1,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":7,\"extra\":[{\"x\":\"\\u0000\"}],\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":7,\"extra\":1e1000,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":7,\"extra\":1e131072,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":7,\"extra\":1e-16384,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":7,\"extra\":[1.5],\"challengeStatus\":\"ACTIVE\"}"
    })
    @DisplayName("jsonb가 거절하는 문자나 정수가 아닌 숫자가 있으면 저장을 시도하지 않고 형식 오류로 던진다")
    void consumeMemberLeft_jsonbUnsupportedText_throwsInvalidMessage(String message) {
        var record = new ConsumerRecord<>("challenge.member.left", 0, 0L, "5", message);
        assertThatThrownBy(() -> consumer.consumeMemberLeft(record))
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        verifyNoInteractions(repository);
    }

    @Test @DisplayName("jsonb 문자 검사는 공통 트리 읽기에 있어 완료 이벤트에도 적용된다 — 짝이 맞는 서로게이트와 다른 제어 문자는 통과한다")
    void consume_jsonbUnsupportedText_appliesToAllListeners() {
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCompleted(
                completed(EVENT.replace("\"event-1\",", "\"event-1\",\"note\":\"a\\u0000\","))))
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCompleted(
                completed(EVENT.replace("\"event-1\",", "\"event-1\",\"note\":1e1000,"))))
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        verifyNoInteractions(repository);

        consumer.consumeRoutineExecutionCompleted(
                completed(EVENT.replace("\"event-1\",", "\"event-1\",\"note\":\"\\ud83d\\ude00\\u0001\",")));
        verify(repository).save(any());
    }

    @Test @DisplayName("개인 루틴 완료와 취소는 랭킹 Inbox에 넣지 않는다")
    void consume_personal_ignores() {
        String personal = "{\"eventId\":\"personal\",\"challengeId\":null,\"userId\":7}";
        consumer.consumeRoutineExecutionCompleted(completed(personal));
        consumer.consumeRoutineExecutionCancelled(cancelled(personal));
        verifyNoInteractions(repository);
    }

    @Test @DisplayName("깨진 JSON은 원인 예외를 보존한 형식 오류로 던지고 로그에는 위치와 길이만 남긴다")
    void consume_unparsable_throwsInvalidMessageWithCause(CapturedOutput output) {
        String broken = "{\"eventId\":\"event-9\",\"secretMarker\":\"ABC-SECRET\",\"challengeId\":";

        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCompleted(completed(broken)))
                .isInstanceOf(BusinessException.class)
                .hasCauseInstanceOf(JsonProcessingException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        assertThat(output.getOut() + output.getErr())
                .contains("ERROR")
                .contains("topic: routine.execution.completed", "partition: 2", "offset: 17",
                        "length: " + broken.length())
                .doesNotContain("ABC-SECRET")
                .doesNotContain("event-9");
        verifyNoInteractions(repository);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"eventId\":\"e\",\"challengeId\":null,\"userId\":7,\"acceptedCount\":3}",
            "{\"eventId\":\"e\",\"userId\":7,\"reachedAt\":\"2026-09-20T00:00:00Z\"}",
            "{\"eventId\":\"e\",\"userId\":7,\"revision\":42}",
            "{\"eventId\":\"e\",\"userId\":7,\"reachedAt\":null}",
            "{\"eventId\":\"e\",\"challengeId\":null,\"acceptedCount\":null,\"reachedAt\":null,\"revision\":null}"
    })
    @DisplayName("challengeId 없이 랭킹 필드 키가 있으면 값이 null이어도 개인 이벤트로 건너뛰지 않고 형식 오류로 던진다")
    void consume_rankingFieldsWithoutChallengeId_throwsInvalidMessage(String message) {
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCompleted(completed(message)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("challengeId")
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCancelled(cancelled(message)))
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        verifyNoInteractions(repository);
    }

    @Test @DisplayName("값이 없는 레코드는 형식 오류로 던진다")
    void consume_nullValue_throwsInvalidMessage() {
        assertThatThrownBy(() -> consumer.consumeMemberJoined(joined(null)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        verifyNoInteractions(repository);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"challengeId\":5,\"userId\":7}",
            "{\"eventId\":null,\"challengeId\":5,\"userId\":7}",
            "{\"eventId\":\"  \",\"challengeId\":5,\"userId\":7}"
    })
    @DisplayName("eventId가 없거나 공백이면 저장하지 않고 형식 오류로 던진다")
    void consume_missingEventId_throwsInvalidMessage(String message) {
        assertThatThrownBy(() -> consumer.consumeMemberJoined(joined(message)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCompleted(completed(message)))
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        verifyNoInteractions(repository);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{}",
            "{\"challengeId\":null,\"userId\":7}",
            "{\"eventId\":\" \",\"userId\":7}"
    })
    @DisplayName("eventId가 없으면 개인 이벤트로 건너뛰지 않고 형식 오류로 던진다")
    void consume_personalWithoutEventId_throwsInvalidMessage(String message) {
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCompleted(completed(message)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("eventId")
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCancelled(cancelled(message)))
                .hasMessageContaining("eventId")
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        verifyNoInteractions(repository);
    }

    @Test @DisplayName("챌린지 이벤트의 reachedAt이 null(0회)이어도 정상 저장한다")
    void consume_challengeZeroCount_stores() {
        String zero = "{\"eventId\":\"event-0\",\"challengeId\":5,\"userId\":7,"
                + "\"acceptedCount\":0,\"reachedAt\":null,\"revision\":43}";
        when(repository.existsByMessageId("event-0")).thenReturn(false);

        consumer.consumeRoutineExecutionCancelled(cancelled(zero));

        verify(repository).save(any(ChallengeInbox.class));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "[1]",
            "\"text\"",
            "{\"eventId\":\"e\",\"challengeId\":\"not-a-number\"}",
            "{\"eventId\":\"e\",\"challengeId\":\"not-a-number\",\"challengeId\":null}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"challengeId\":null}"
    })
    @DisplayName("객체가 아니거나 필드 타입이 맞지 않거나 키가 중복되면 형식 오류로 던진다")
    void consume_wrongShape_throwsInvalidMessage(String message) {
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCompleted(completed(message)))
                .isInstanceOf(BusinessException.class)
                .hasCauseInstanceOf(JsonProcessingException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCancelled(cancelled(message)))
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        verifyNoInteractions(repository);
    }

    @Test @DisplayName("본문이 JSON null이면 형식 오류로 던진다")
    void consume_nullBody_throwsInvalidMessage() {
        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCancelled(cancelled("null")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
        verifyNoInteractions(repository);
    }

    @Test @DisplayName("Inbox 저장이 DB 오류로 실패하면 원래 예외를 그대로 던져 재시도 대상이 된다")
    void consume_saveFails_propagatesOriginalException() {
        when(repository.existsByMessageId("event-1")).thenReturn(false);
        when(repository.save(any(ChallengeInbox.class))).thenThrow(new QueryTimeoutException("db down"));

        assertThatThrownBy(() -> consumer.consumeRoutineExecutionCompleted(completed(EVENT)))
                .isInstanceOf(QueryTimeoutException.class);
    }

    private static ConsumerRecord<String, String> completed(String value) {
        return new ConsumerRecord<>(KafkaTopic.ROUTINE_EXECUTION_COMPLETED, 2, 17L, "5", value);
    }

    private static ConsumerRecord<String, String> cancelled(String value) {
        return new ConsumerRecord<>(KafkaTopic.ROUTINE_EXECUTION_CANCELLED, 2, 17L, "5", value);
    }

    private static ConsumerRecord<String, String> joined(String value) {
        return new ConsumerRecord<>(KafkaTopic.CHALLENGE_MEMBER_JOINED, 2, 17L, "5", value);
    }
}
