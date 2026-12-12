package com.routinely.routine_service.infrastructure.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.routine_service.domain.inbox.InboxStatus;
import com.routinely.routine_service.domain.inbox.RoutineInbox;
import com.routinely.routine_service.domain.inbox.RoutineInboxRepository;
import com.routinely.core.time.RoutinelyClocks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("ChallengeStartedConsumer")
class ChallengeStartedConsumerTest {

    private static final Clock CLOCK =
            RoutinelyClocks.micros(Clock.fixed(Instant.parse("2026-11-10T00:00:05.123456789Z"), ZoneId.of("Asia/Seoul")));

    private static final String MESSAGE = """
            {"eventId":"evt-1","occurredAt":"2026-11-10T00:00:00Z","challengeId":5,\
            "challengeName":"30일 러닝 챌린지","startedAt":"2026-11-10","endedAt":"2026-12-09",\
            "routineTitle":"저녁 러닝 30분","categoryCode":"EXERCISE","scheduleType":"SPECIFIC_DAYS",\
            "daysOfWeek":["MON","WED","FRI"],"targetCount":null,"leaderUserId":100,\
            "members":[{"userId":100,"joinedAt":"2026-11-01"},{"userId":200,"joinedAt":"2026-11-02"}]}""";

    private RoutineInboxRepository inboxRepository;
    private ChallengeStartedConsumer consumer;

    @BeforeEach
    void setUp() {
        inboxRepository = mock(RoutineInboxRepository.class);
        consumer = new ChallengeStartedConsumer(inboxRepository, new ObjectMapper(), CLOCK);
    }

    @Test
    @DisplayName("정상_수신시_원문을_RECEIVED_상태로_Inbox에_저장한다")
    void consume_success() {
        when(inboxRepository.existsByMessageId("evt-1")).thenReturn(false);

        consumer.consume(record(MESSAGE));

        ArgumentCaptor<RoutineInbox> captor = ArgumentCaptor.forClass(RoutineInbox.class);
        verify(inboxRepository).save(captor.capture());
        RoutineInbox saved = captor.getValue();
        // 수신 시각은 주입된 Clock에서 마이크로초로 만든다(#213)
        assertThat(saved.getReceivedAt()).isEqualTo(LocalDateTime.parse("2026-11-10T09:00:05.123456"));
        assertThat(saved.getMessageId()).isEqualTo("evt-1");
        assertThat(saved.getEventType()).isEqualTo("challenge.started");
        assertThat(saved.getStatus()).isEqualTo(InboxStatus.RECEIVED);
        assertThat(saved.getAggregateType()).isEqualTo("CHALLENGE");
        assertThat(saved.getAggregateId()).isEqualTo(5L);
        assertThat(saved.getPayload()).isEqualTo(MESSAGE);
    }

    @Test
    @DisplayName("필수_필드가_빠진_메시지도_리스너는_따지지_않고_저장한다")
    void consume_missingRequiredFields_storesAnyway() {
        String withoutEndedAt = """
                {"eventId":"evt-2","challengeId":5,"routineTitle":"저녁 러닝 30분","members":[]}""";
        when(inboxRepository.existsByMessageId("evt-2")).thenReturn(false);

        consumer.consume(record(withoutEndedAt));

        verify(inboxRepository).save(any(RoutineInbox.class));
    }

    @Test
    @DisplayName("중복_수신시_저장하지_않고_무시한다")
    void consume_duplicate_skipsSave() {
        when(inboxRepository.existsByMessageId("evt-1")).thenReturn(true);

        consumer.consume(record(MESSAGE));

        verify(inboxRepository, never()).save(any(RoutineInbox.class));
    }

    @Test
    @DisplayName("동시_수신_race로_UNIQUE_위반이_나면_재조회_후_무시하고_ACK한다")
    void consume_concurrentDuplicate_swallows() {
        when(inboxRepository.existsByMessageId("evt-1")).thenReturn(false, true);
        when(inboxRepository.save(any(RoutineInbox.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        assertThatNoException().isThrownBy(() -> consumer.consume(record(MESSAGE)));
    }

    @Test
    @DisplayName("중복이_아닌_DB_제약_위반은_삼키지_않는다")
    void consume_otherConstraintViolation_rethrows() {
        when(inboxRepository.existsByMessageId("evt-1")).thenReturn(false, false);
        when(inboxRepository.save(any(RoutineInbox.class)))
                .thenThrow(new DataIntegrityViolationException("not-null"));

        assertThatThrownBy(() -> consumer.consume(record(MESSAGE)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("JSON으로_읽을_수_없는_메시지는_저장하지_않고_예외를_던진다")
    void consume_unparsable_throwsException() {
        assertThatThrownBy(() -> consumer.consume(record("{not-json")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("역직렬화")
                .hasCauseInstanceOf(JsonProcessingException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);

        verify(inboxRepository, never()).save(any(RoutineInbox.class));
    }

    @Test
    @DisplayName("eventId가_없는_메시지는_멱등성_키가_없어_저장하지_않고_예외를_던진다")
    void consume_withoutEventId_throwsException() {
        assertThatThrownBy(() -> consumer.consume(record("{\"challengeId\":5}")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("eventId")
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);

        verify(inboxRepository, never()).save(any(RoutineInbox.class));
    }

    @Test
    @DisplayName("eventId가_공백인_메시지도_형식_오류로_던진다")
    void consume_blankEventId_throwsException() {
        assertThatThrownBy(() -> consumer.consume(record("{\"eventId\":\"  \",\"challengeId\":5}")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);

        verify(inboxRepository, never()).save(any(RoutineInbox.class));
    }

    @Test
    @DisplayName("Inbox_저장이_DB_오류로_실패하면_형식_오류가_아닌_원래_예외를_그대로_던진다")
    void consume_saveFails_propagatesOriginalException() {
        when(inboxRepository.existsByMessageId("evt-db")).thenReturn(false);
        when(inboxRepository.save(any(RoutineInbox.class))).thenThrow(new QueryTimeoutException("db down"));

        assertThatThrownBy(() -> consumer.consume(record("{\"eventId\":\"evt-db\",\"challengeId\":5}")))
                .isInstanceOf(QueryTimeoutException.class);
    }

    @Test
    @DisplayName("값이_없는_레코드는_형식_오류로_던진다")
    void consume_nullValue_throwsException() {
        assertThatThrownBy(() -> consumer.consume(record(null)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_EVENT_MESSAGE);

        verify(inboxRepository, never()).save(any(RoutineInbox.class));
    }

    @Test
    @DisplayName("역직렬화_실패시_ERROR_로그에_위치와_길이만_남기고_원문은_남기지_않는다")
    void consume_unparsable_logsLocationWithoutRawMessage(CapturedOutput output) {
        // 원문에만 있는 표식으로 본문 일부라도 로그에 새는지 본다 — Jackson 예외 메시지 조각 포함
        String broken = "{\"eventId\":\"evt-9\",\"challengeId\":5,\"secretMarker\":\"ABC-SECRET\",\"members\":[{\"userId\":";

        assertThatThrownBy(() -> consumer.consume(record(broken))).isInstanceOf(BusinessException.class);

        assertThat(output.getOut() + output.getErr())
                .contains("ERROR")
                .contains("[Inbox] 역직렬화 실패")
                .contains("topic: challenge.started", "partition: 3", "offset: 42", "length: " + broken.length())
                .doesNotContain("ABC-SECRET")
                .doesNotContain("evt-9");
    }

    private static ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>("challenge.started", 3, 42L, "5", value);
    }
}
