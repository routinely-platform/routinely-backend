package com.routinely.challenge_service.infrastructure.kafka;

import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.KafkaUtils;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.util.backoff.FixedBackOff;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("KafkaConsumerErrorConfig")
class KafkaConsumerErrorConfigTest {

    private static final ConsumerRecord<String, String> RECORD =
            new ConsumerRecord<>("routine.execution.completed", 2, 41L, "5", "{\"eventId\":\"evt-1\"}");

    @Test
    @DisplayName("DLT_목적지는_원래토픽에_-dlt를_붙이고_파티션은_지정하지_않는다")
    void dltDestination_suffixAndNoPartition() {
        TopicPartition destination = KafkaConsumerErrorConfig.dltDestination(RECORD, new RuntimeException());

        assertThat(destination.topic()).isEqualTo("routine.execution.completed-dlt");
        assertThat(destination.partition()).isEqualTo(-1);
    }

    @Test
    @DisplayName("기본_백오프는_1초부터_2배씩_최대30초로_6회_재시도한다")
    void backOff_exponentialSixRetries() {
        ExponentialBackOffWithMaxRetries backOff = KafkaConsumerErrorConfig.backOff();
        BackOffExecution execution = backOff.start();

        List<Long> intervals = new ArrayList<>();
        long next;
        while ((next = execution.nextBackOff()) != BackOffExecution.STOP) {
            intervals.add(next);
        }

        assertThat(intervals).containsExactly(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L);
    }

    @Test
    @DisplayName("형식_오류는_컨테이너가_감싸도_재시도_없이_바로_격리한다")
    void backOffFor_invalidMessage_noRetry() {
        BusinessException invalid = new BusinessException(ErrorCode.INVALID_EVENT_MESSAGE, "eventId 없음");
        Exception wrapped = new ListenerExecutionFailedException("listener failed", invalid);

        BackOff backOff = KafkaConsumerErrorConfig.backOffFor(RECORD, wrapped);

        assertThat(backOff).isNotNull();
        assertThat(backOff.start().nextBackOff()).isEqualTo(BackOffExecution.STOP);
    }

    @Test
    @DisplayName("일시_장애는_null을_돌려_기본_백오프를_쓴다")
    void backOffFor_transientFailure_usesDefault() {
        Exception wrapped = new ListenerExecutionFailedException("listener failed", new QueryTimeoutException("db down"));

        assertThat(KafkaConsumerErrorConfig.backOffFor(RECORD, wrapped)).isNull();
    }

    @Test
    @DisplayName("다른_코드의_BusinessException은_형식_오류로_보지_않는다")
    void backOffFor_otherBusinessException_usesDefault() {
        Exception wrapped = new ListenerExecutionFailedException("listener failed",
                new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR));

        assertThat(KafkaConsumerErrorConfig.backOffFor(RECORD, wrapped)).isNull();
    }

    @Test
    @DisplayName("DLT_발행이_성공하면_토픽별_카운터를_올린다")
    void countingRecoverer_success_increments() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        List<ConsumerRecord<?, ?>> delegated = new ArrayList<>();
        ConsumerRecordRecoverer recoverer =
                KafkaConsumerErrorConfig.countingRecoverer((record, ex) -> delegated.add(record), registry);

        recoverer.accept(RECORD, new RuntimeException("boom"));

        assertThat(delegated).containsExactly(RECORD);
        assertThat(registry.get("routinely.kafka.dlt")
                .tag("service", "challenge-service")
                .tag("topic", "routine.execution.completed")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("DLT_발행이_실패하면_카운터를_올리지_않고_예외를_그대로_던진다")
    void countingRecoverer_failure_propagatesWithoutCounting() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ConsumerRecordRecoverer recoverer = KafkaConsumerErrorConfig.countingRecoverer((record, ex) -> {
            throw new IllegalStateException("dlt send failed");
        }, registry);

        assertThatThrownBy(() -> recoverer.accept(RECORD, new RuntimeException("boom")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("dlt send failed");
        assertThat(registry.find("routinely.kafka.dlt").counter()).isNull();
    }

    @Test
    @DisplayName("형식_오류_격리_로그는_키와_원인_예외_메시지를_남기지_않고_위치와_클래스명과_사유만_남긴다")
    void countingRecoverer_invalid_logsWithoutCauseMessages(CapturedOutput output) {
        // Jackson 예외 메시지처럼 원인 예외의 메시지에 본문 조각이 든 경우
        BusinessException invalid = new BusinessException(ErrorCode.INVALID_EVENT_MESSAGE,
                "challenge.started 이벤트 역직렬화에 실패했습니다.",
                new IllegalArgumentException("Cannot deserialize value from String \"DLT-LOG-MARKER\""));
        ConsumerRecordRecoverer recoverer =
                KafkaConsumerErrorConfig.countingRecoverer((record, ex) -> { }, new SimpleMeterRegistry());

        ConsumerRecord<String, String> record =
                new ConsumerRecord<>(RECORD.topic(), 2, 41L, "REVIEW-KEY-MARKER", "{\"eventId\":\"evt-1\"}");

        recoverer.accept(record, new ListenerExecutionFailedException("listener failed", invalid));

        assertThat(output.getOut() + output.getErr())
                .contains("[DLT] 형식 오류 메시지 격리", "topic: " + RECORD.topic(), "partition: 2", "offset: 41",
                        "length: " + record.value().length(),
                        "역직렬화에 실패했습니다",
                        "ListenerExecutionFailedException > BusinessException > IllegalArgumentException")
                .doesNotContain("DLT-LOG-MARKER")
                .doesNotContain("REVIEW-KEY-MARKER")
                .doesNotContain("evt-1");
    }

    @Test
    @DisplayName("일시_장애_격리_로그는_스택까지_남긴다")
    void countingRecoverer_transient_logsStackTrace(CapturedOutput output) {
        ConsumerRecordRecoverer recoverer =
                KafkaConsumerErrorConfig.countingRecoverer((record, ex) -> { }, new SimpleMeterRegistry());

        recoverer.accept(RECORD, new ListenerExecutionFailedException("listener failed",
                new QueryTimeoutException("db down")));

        assertThat(output.getOut() + output.getErr())
                .contains("[DLT] 수신 메시지 격리", "QueryTimeoutException", "db down", "at ");
    }

    @Test
    @DisplayName("에러_핸들러는_예외_타입이_바뀌어도_재시도_횟수를_이어서_센다")
    void errorHandler_keepsCountingOnExceptionChange() {
        List<Exception> recovered = new ArrayList<>();
        DefaultErrorHandler handler =
                KafkaConsumerErrorConfig.errorHandler((record, ex) -> recovered.add(ex), new FixedBackOff(0L, 6L));
        Consumer<?, ?> consumer = mock(Consumer.class);
        MessageListenerContainer container = mock(MessageListenerContainer.class);

        // 두 종류의 DB 예외가 번갈아 난다 — 첫 시도 + 재시도 6회 = 7번째 실패에서 격리해야 한다
        for (int attempt = 1; attempt <= 7; attempt++) {
            Exception failure = new ListenerExecutionFailedException("listener failed", attempt % 2 == 0
                    ? new QueryTimeoutException("timeout")
                    : new DataAccessResourceFailureException("connection lost"));
            try {
                handler.handleRemaining(failure, List.of(RECORD), consumer, container);
            } catch (RuntimeException retry) {
                // 아직 재시도 중이면 컨테이너에 되감기를 알리려고 던진다
            }
            assertThat(recovered).as("attempt %d", attempt).hasSize(attempt < 7 ? 0 : 1);
        }
    }

    @Test
    @DisplayName("ProducerRecord_로그_형식에는_토픽과_파티션만_남긴다")
    void producerRecordFormatter_excludesKeyAndValue() {
        new KafkaProducerLogConfig();

        String formatted = KafkaUtils.format(new ProducerRecord<>("challenge.started-dlt", 1, "KEY-MARKER", "BODY-MARKER"));

        assertThat(formatted).contains("challenge.started-dlt", "1")
                .doesNotContain("KEY-MARKER")
                .doesNotContain("BODY-MARKER");
    }

    @Test
    @DisplayName("발행_실패_로그에는_키와_본문을_남기지_않는다")
    void producerListener_excludesContents(CapturedOutput output) {
        LoggingProducerListener<Object, Object> listener = new KafkaProducerLogConfig().kafkaProducerListener();

        listener.onError(new ProducerRecord<>("challenge.started-dlt", "KEY-MARKER", "BODY-MARKER"), null,
                new IllegalStateException("send failed"));

        assertThat(output.getOut() + output.getErr())
                .contains("challenge.started-dlt")
                .doesNotContain("KEY-MARKER")
                .doesNotContain("BODY-MARKER");
    }
}
