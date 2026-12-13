package com.routinely.challenge_service.infrastructure.kafka;

import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.FixedBackOff;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.StringJoiner;

/**
 * {@code @KafkaListener} 공통 에러 핸들러 — 백오프 재시도 후 DLT 격리. (#235, ADR-0014 개정)
 *
 * <p>리스너는 Inbox에 <b>저장만</b> 하므로 여기까지 오는 실패는 둘 중 하나다.
 * <ul>
 *     <li><b>일시 장애</b>(DB 연결 끊김 · 타임아웃) — 지수 백오프로 재시도한다. 1s → 2s → … → 최대 30s, 6회(대기 합계 61s)</li>
 *     <li><b>형식 오류</b>({@link ErrorCode#INVALID_EVENT_MESSAGE}) — 다시 읽어도 같으므로 재시도 없이 바로 격리한다</li>
 * </ul>
 * 재시도를 다 쓰거나 형식 오류면 원문을 {@code {원래 토픽}-dlt}에 보낸다. <b>DLT 발행이 성공해야만</b> 원래 오프셋이
 * 커밋된다 — 발행이 실패하면 예외가 나서 레코드를 다시 읽는다. 기본값(지연 없이 10회 → 로그만 남기고 커밋)은
 * 짧은 DB 장애에도 메시지를 잃었다.
 *
 * <p>DLT 레코드에는 원래 토픽 · 파티션 · 오프셋 · 예외 클래스 · 메시지 헤더가 붙는다. <b>스택 트레이스 헤더는 뺀다</b> —
 * 스택은 격리 시 ERROR 로그에 남는다. 단 <b>형식 오류는 원인 사슬을 로그에 찍지 않는다</b> — Jackson 예외 메시지에
 * 본문 조각이 들어가기 때문이다. 위치 · 길이와 함께 클래스명과 우리가 쓴 {@link BusinessException} 메시지만 남기고
 * 키도 남기지 않는다(#235 ⑩ · ⑪).
 *
 * <p><b>예외 타입이 바뀌어도 재시도 횟수를 이어서 센다</b>({@code resetStateOnExceptionChange=false}). Spring Kafka 기본값은
 * 같은 레코드에서 예외 클래스가 바뀔 때마다 백오프를 처음부터 다시 시작해, DB 예외 두 종류가 번갈아 나면 DLT로 가지 않고
 * 파티션이 계속 멈춘다.
 *
 * <p><b>DLT 토픽은 배포 전제</b>다. 브로커 자동 생성을 켜거나, 미리 만들고 서비스 계정에 쓰기 권한을 준다.
 * 토픽이 없거나 권한이 없으면 발행이 실패해 오프셋이 넘어가지 않고 같은 레코드를 계속 다시 읽는다.
 * 보존 기간은 원래 토픽 이상으로 둔다 — 원문은 DLT에만 남는다.
 *
 * <p><b>Outbox 규칙의 예외</b>: {@link DeadLetterPublishingRecoverer}는 {@code KafkaTemplate}으로 바로 발행한다.
 * 이 경로에는 발행과 원자적으로 묶을 도메인 변경이 없고, 실패 원인이 DB 장애일 때 DB 경유 격리는 함께 막힌다.
 * 그래서 <b>수신 실패 격리에 한정해</b> 직접 발행을 허용한다(ADR-0012 개정).
 *
 * <p>백오프 동안 컨슈머 스레드가 잠든다 — 같은 스레드가 맡은 다른 파티션도 멈춘다. 한 번의 대기 + 처리 시간은
 * {@code max.poll.interval.ms}(기본 5분)보다 짧아야 한다. Spring Boot는 이 {@code CommonErrorHandler} 빈을
 * 기본 리스너 컨테이너 팩토리에 자동으로 붙인다.
 */
@Slf4j
@Configuration
public class KafkaConsumerErrorConfig {

    static final String DLT_SUFFIX = "-dlt";
    static final long INITIAL_INTERVAL_MS = 1_000L;
    static final double MULTIPLIER = 2.0;
    static final long MAX_INTERVAL_MS = 30_000L;
    static final int MAX_RETRIES = 6;

    private static final String SERVICE = "challenge-service";
    private static final String DLT_COUNTER = "routinely.kafka.dlt";

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafkaTemplate,
                                                 MeterRegistry meterRegistry) {
        DeadLetterPublishingRecoverer deadLetter =
                new DeadLetterPublishingRecoverer(kafkaTemplate, KafkaConsumerErrorConfig::dltDestination);
        // 스택 트레이스 헤더는 레코드를 수 KB 키운다. 스택은 countingRecoverer의 ERROR 로그에 남긴다(#235 리뷰 ⑧)
        deadLetter.excludeHeader(DeadLetterPublishingRecoverer.HeaderNames.HeadersToAdd.EX_STACKTRACE);
        return errorHandler(countingRecoverer(deadLetter, meterRegistry), backOff());
    }

    /** 빈과 테스트가 같은 조립을 쓴다 — 테스트는 대기 없는 백오프를 넣어 재시도 횟수만 본다. */
    static DefaultErrorHandler errorHandler(ConsumerRecordRecoverer recoverer, BackOff defaultBackOff) {
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, defaultBackOff);
        handler.setBackOffFunction(KafkaConsumerErrorConfig::backOffFor);
        handler.setResetStateOnExceptionChange(false);
        return handler;
    }

    /** 파티션 -1 — 원래 키로 프로듀서가 고른다. DLT 파티션 수를 원래 토픽과 맞출 필요가 없다. */
    static TopicPartition dltDestination(ConsumerRecord<?, ?> record, Exception exception) {
        return new TopicPartition(record.topic() + DLT_SUFFIX, -1);
    }

    static ExponentialBackOffWithMaxRetries backOff() {
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(MAX_RETRIES);
        backOff.setInitialInterval(INITIAL_INTERVAL_MS);
        backOff.setMultiplier(MULTIPLIER);
        backOff.setMaxInterval(MAX_INTERVAL_MS);
        return backOff;
    }

    /** 형식 오류는 재시도 0회. 그 밖에는 null을 돌려 기본 백오프({@link #backOff()})를 쓰게 한다. */
    static BackOff backOffFor(ConsumerRecord<?, ?> record, Exception exception) {
        return BusinessException.isCausedBy(exception, ErrorCode.INVALID_EVENT_MESSAGE)
                ? new FixedBackOff(0L, 0L)
                : null;
    }

    /** DLT 발행이 성공한 뒤에만 센다 — {@code delegate}가 던지면 카운터를 올리지 않고 그대로 전파한다. */
    static ConsumerRecordRecoverer countingRecoverer(ConsumerRecordRecoverer delegate, MeterRegistry meterRegistry) {
        return (record, exception) -> {
            delegate.accept(record, exception);
            Counter.builder(DLT_COUNTER)
                    .description("DLT로 격리한 수신 메시지 수 — 0보다 크면 원인 확인 후 재투입이 필요하다")
                    .tag("service", SERVICE)
                    .tag("topic", record.topic())
                    .register(meterRegistry)
                    .increment();
            if (BusinessException.isCausedBy(exception, ErrorCode.INVALID_EVENT_MESSAGE)) {
                // 원인 예외(Jackson)의 메시지에 본문 조각이 들어간다 — 예외 객체를 넘기지 않는다(#235 ⑪).
                // 키도 발행 측이 넣은 값이라 형식 오류면 믿을 수 없다 — 위치와 길이만 남긴다(⑩)
                log.error("[DLT] 형식 오류 메시지 격리 - topic: {}, partition: {}, offset: {}, length: {}, cause: {}",
                        record.topic(), record.partition(), record.offset(), valueLength(record), describeInvalid(exception));
            } else {
                log.error("[DLT] 수신 메시지 격리 - topic: {}, partition: {}, offset: {}, key: {}",
                        record.topic(), record.partition(), record.offset(), record.key(), exception);
            }
        };
    }

    private static int valueLength(ConsumerRecord<?, ?> record) {
        return record.value() == null ? 0 : record.value().toString().length();
    }

    /**
     * 형식 오류 격리 로그용 요약 — 원인 사슬의 클래스명과, 형식 오류 {@link BusinessException}의 메시지만 남긴다.
     * 그 메시지는 리스너가 고정 문구로 쓴 것이라 본문이 들어가지 않는다. 다른 예외의 메시지는 남기지 않는다.
     */
    static String describeInvalid(Throwable exception) {
        StringJoiner chain = new StringJoiner(" > ");
        String reason = null;
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = exception; current != null && visited.add(current); current = current.getCause()) {
            chain.add(current.getClass().getSimpleName());
            if (reason == null && current instanceof BusinessException business
                    && business.getErrorCode() == ErrorCode.INVALID_EVENT_MESSAGE) {
                reason = business.getMessage();
            }
        }
        return reason + " [" + chain + "]";
    }
}
