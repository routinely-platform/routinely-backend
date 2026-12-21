package com.routinely.routine_service.infrastructure.kafka;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.time.RoutinelyClocks;
import com.routinely.routine_service.domain.inbox.InboxStatus;
import com.routinely.routine_service.domain.inbox.RoutineInbox;
import com.routinely.routine_service.domain.inbox.RoutineInboxRepository;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("ChallengeMemberLeftConsumer")
class ChallengeMemberLeftConsumerTest {

    private static final Clock CLOCK =
            RoutinelyClocks.micros(Clock.fixed(Instant.parse("2026-11-20T00:00:05Z"), ZoneId.of("Asia/Seoul")));

    private static final String MESSAGE = """
            {"eventId":"evt-left","occurredAt":"2026-11-20T00:00:00Z","challengeId":5,"userId":200,\
            "reason":"LEFT","challengeStatus":"ACTIVE"}""";

    private RoutineInboxRepository inboxRepository;
    private ChallengeMemberLeftConsumer consumer;

    @BeforeEach
    void setUp() {
        inboxRepository = mock(RoutineInboxRepository.class);
        // 운영 매퍼(Spring Boot 기본)처럼 모르는 필드를 무시한다 — 기본 ObjectMapper는 모르는 필드를 거절해 트리 검사의 누락을 가린다
        consumer = new ChallengeMemberLeftConsumer(inboxRepository,
                new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false), CLOCK);
    }

    private static ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>("challenge.member.left", 0, 7L, "5", value);
    }

    @Test
    @DisplayName("정상_수신시_원문을_challengeId_집합체로_RECEIVED_저장한다")
    void consume_success() {
        when(inboxRepository.existsByMessageId("evt-left")).thenReturn(false);

        consumer.consume(record(MESSAGE));

        ArgumentCaptor<RoutineInbox> captor = ArgumentCaptor.forClass(RoutineInbox.class);
        verify(inboxRepository).save(captor.capture());
        RoutineInbox saved = captor.getValue();
        assertThat(saved.getMessageId()).isEqualTo("evt-left");
        assertThat(saved.getEventType()).isEqualTo("challenge.member.left");
        assertThat(saved.getStatus()).isEqualTo(InboxStatus.RECEIVED);
        assertThat(saved.getAggregateType()).isEqualTo("CHALLENGE");
        assertThat(saved.getAggregateId()).isEqualTo(5L);
        assertThat(saved.getPayload()).isEqualTo(MESSAGE);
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
    @DisplayName("newLeaderUserId_challengeName이_없거나_null이거나_값이어도_그대로_RECEIVED_저장한다(#159)")
    void consume_leaderSuccessionFields_oldNullOrValue_stored(String message) {
        when(inboxRepository.existsByMessageId("evt-left")).thenReturn(false);

        consumer.consume(record(message));

        ArgumentCaptor<RoutineInbox> captor = ArgumentCaptor.forClass(RoutineInbox.class);
        verify(inboxRepository).save(captor.capture());
        assertThat(captor.getValue().getPayload()).isEqualTo(message);
    }

    @Test
    @DisplayName("같은_eventId가_이미_있으면_저장하지_않는다")
    void consume_duplicate_skips() {
        when(inboxRepository.existsByMessageId("evt-left")).thenReturn(true);

        consumer.consume(record(MESSAGE));

        verify(inboxRepository, never()).save(any());
    }

    @Test
    @DisplayName("challengeStatus가_없는_옛_left는_형식오류로_던지고_로그에는_원문을_남기지_않는다")
    void consume_missingStatus_throwsInvalidMessage(CapturedOutput output) {
        String legacy = """
                {"eventId":"evt-old","occurredAt":"2026-06-06T00:00:00Z","challengeId":5,"userId":200,"reason":"LEFT"}""";

        assertThatThrownBy(() -> consumer.consume(record(legacy)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE));
        verifyNoInteractions(inboxRepository);
        assertThat(output).contains("offset: 7").doesNotContain("evt-old");
    }

    // 각 입력은 정상 메시지에서 결함 하나만 바꾼 것이다 — 앞선 검사가 빠져도 뒤 검사가 같은 예외로 가려 주지 않게 한다.
    // 예외 하나: 객체 여부 검사는 []·null을 eventId 검사도 거절해 결과로 구별되지 않는다(방어용으로 둔다).
    // " ACTIVE "는 허용값 검사가 빠지면 Jackson이 ACTIVE로 받는다. NUL · 짝 없는 서로게이트는 jsonb가 거절하는 문자다.
    // 실수 표기는 jsonb가 거절하거나(1e131072 · 1e-16384) 1,001자리로 바꿔 처리 단계에서 다시 읽지 못한다(1e1000)
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"DELETED\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"waiting\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":null}",
            "{\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\" \",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":7,\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "not-json",
            "[]",
            "null",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200.9,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":\"5\",\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":{\"x\":1},\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":123,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":true,\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}{}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"} trailing",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\" ACTIVE \"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":9223372036854775808,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\\u0000\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\\ud800\",\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"\\u0000\":1,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"extra\":1e1000,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"extra\":1e131072,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"extra\":1e-16384,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"extra\":1.5,\"challengeStatus\":\"ACTIVE\"}",
            "{\"eventId\":\"e\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"extra\":[{\"x\":\"\\u0000\"}],\"challengeStatus\":\"ACTIVE\"}"
    })
    @DisplayName("상태값이_틀리거나_eventId가_없거나_id가_정수가_아니거나_필드타입이_틀리거나_JSON객체가_아니거나_뒤에_토큰이_남거나_jsonb가_거절하는_문자가_있으면_형식오류로_던진다")
    void consume_invalid_throwsInvalidMessage(String message) {
        assertThatThrownBy(() -> consumer.consume(record(message)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE));
        verifyNoInteractions(inboxRepository);
    }

    @Test
    @DisplayName("eventId가_정확히_100자면_저장한다")
    void consume_eventIdAtLimit_stores() {
        String id = "a".repeat(100);
        consumer.consume(record(MESSAGE.replace("evt-left", id)));
        ArgumentCaptor<RoutineInbox> captor = ArgumentCaptor.forClass(RoutineInbox.class);
        verify(inboxRepository).save(captor.capture());
        assertThat(captor.getValue().getMessageId()).isEqualTo(id);
    }

    @Test
    @DisplayName("long_범위를_넘는_userId는_DTO_변환_전에_정수_검사에서_거절한다")
    void consume_idOutOfLongRange_rejectedByIdCheck() {
        String overflow = MESSAGE.replace("\"userId\":200", "\"userId\":9223372036854775808");
        // 변환 단계도 같은 오류 코드로 거절하므로, 범위 검사가 빠진 것을 메시지로 구별한다
        assertThatThrownBy(() -> consumer.consume(record(overflow)))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);
                    assertThat(e.getMessage()).contains("정수가 아닙니다");
                });
        verifyNoInteractions(inboxRepository);
    }

    @Test
    @DisplayName("eventId_길이는_코드포인트로_센다_이모지_100자는_저장하고_101자는_형식오류로_던진다")
    void consume_eventIdLength_countsCodePoints() {
        String hundred = "\uD83D\uDE00".repeat(100);
        consumer.consume(record(MESSAGE.replace("evt-left", hundred)));
        ArgumentCaptor<RoutineInbox> captor = ArgumentCaptor.forClass(RoutineInbox.class);
        verify(inboxRepository).save(captor.capture());
        assertThat(captor.getValue().getMessageId()).isEqualTo(hundred);

        assertThatThrownBy(() -> consumer.consume(record(MESSAGE.replace("evt-left", hundred + "\uD83D\uDE00"))))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE));
    }

    @Test
    @DisplayName("값이_없는_레코드는_형식오류로_던진다")
    void consume_nullValue_throwsInvalidMessage() {
        assertThatThrownBy(() -> consumer.consume(record(null)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE));
    }

    @Test
    @DisplayName("challengeStatus_중복키는_마지막값으로_받지않고_형식오류로_던진다")
    void consume_duplicateStatusKey_throwsInvalidMessage() {
        String duplicated = """
                {"eventId":"e","occurredAt":"2026-11-20T00:00:00Z","challengeId":5,"userId":200,"reason":"LEFT","challengeStatus":"ACTIVE","challengeStatus":"WAITING"}""";

        assertThatThrownBy(() -> consumer.consume(record(duplicated)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE));
        verifyNoInteractions(inboxRepository);
    }

    @Test
    @DisplayName("userId가_문자열이면_Inbox에_넣지않고_형식오류로_던지며_로그에_값을_남기지_않는다")
    void consume_textUserId_throwsInvalidMessage_withoutLoggingValue(CapturedOutput output) {
        String textUserId = """
                {"eventId":"e","challengeId":5,"userId":"log-marker","challengeStatus":"ACTIVE"}""";

        assertThatThrownBy(() -> consumer.consume(record(textUserId)))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE));
        verifyNoInteractions(inboxRepository);
        assertThat(output).contains("offset: 7").doesNotContain("log-marker");
    }
}
