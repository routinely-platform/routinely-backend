package com.routinely.challenge_service.infrastructure.kafka;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.support.KafkaUtils;
import org.springframework.kafka.support.LoggingProducerListener;

/**
 * 발행 실패 로그에서 메시지 키 · 본문을 뺀다(#235 ⑫).
 *
 * <p>Boot 기본 {@link LoggingProducerListener}는 전송이 실패하면 키와 본문을 최대 100자까지 ERROR로 남긴다.
 * DLT 발행(원문 그대로)과 Outbox 발행(사용자 데이터가 든 이벤트) 모두 이 템플릿을 쓰므로 서비스 전체에서 끈다.
 * 실패 위치는 토픽 · 예외로 남고, Outbox 실패는 폴러가 outbox id · eventType · idempotencyKey를 따로 남긴다.
 *
 * <p>Boot는 {@code ProducerListener} 빈이 있으면 기본 리스너를 만들지 않고 이 빈을 {@code KafkaTemplate}에 붙인다.
 *
 * <p>{@code KafkaTemplate}의 DEBUG · TRACE 로그({@code Failed to send} · {@code Sending})는 리스너를 거치지 않고
 * {@link KafkaUtils#format(ProducerRecord)}로 레코드 전체를 찍는다. 그 포맷터를 토픽 · 파티션만 남기게 바꿔
 * 로그 레벨과 무관하게 키 · 본문이 나가지 않게 한다(#235 ⑬). 정적 전역 설정이라 이 JVM의 모든 {@code KafkaTemplate}에 적용된다.
 */
@Configuration
public class KafkaProducerLogConfig {

    public KafkaProducerLogConfig() {
        KafkaUtils.setProducerRecordFormatter(KafkaProducerLogConfig::formatWithoutContents);
    }

    static String formatWithoutContents(ProducerRecord<?, ?> record) {
        return "ProducerRecord(topic=" + record.topic() + ", partition=" + record.partition() + ")";
    }

    @Bean
    public LoggingProducerListener<Object, Object> kafkaProducerListener() {
        LoggingProducerListener<Object, Object> listener = new LoggingProducerListener<>();
        listener.setIncludeContents(false);
        return listener;
    }
}
