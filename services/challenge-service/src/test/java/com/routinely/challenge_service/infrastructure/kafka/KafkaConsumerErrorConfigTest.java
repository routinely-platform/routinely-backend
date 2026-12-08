package com.routinely.challenge_service.infrastructure.kafka;

import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
}
