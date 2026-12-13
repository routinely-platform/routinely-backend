package com.routinely.routine_service.infrastructure.kafka;

import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.kafka.test.utils.KafkaTestUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 실제 브로커에서 에러 핸들러가 재시도 · DLT 격리 · 오프셋 진행을 하는지 본다(#235).
 * DB 없이 리스너만 실패시킨다 — 설정 빈을 그대로 컨테이너에 붙인다.
 *
 * <p>DLT 레코드가 보인 시점과 카운터 증가 · 오프셋 커밋은 다른 스레드에서 순서 없이 일어난다.
 * 그래서 그 둘은 바로 읽지 않고 시간 제한 안에서 폴링한다.
 */
@DisplayName("Kafka 컨슈머 에러 처리 — 임베디드 브로커")
class KafkaConsumerErrorHandlingEmbeddedTest {

    private static final String INVALID_TOPIC = "e2e.invalid";
    private static final String TRANSIENT_TOPIC = "e2e.transient";

    private static final Duration AWAIT = Duration.ofSeconds(10);
    /** 임베디드 브로커가 시작하며 덮어쓰는 시스템 속성 — 같은 JVM의 다른 테스트로 새지 않게 되돌린다. */
    private static final List<String> BROKER_PROPERTIES =
            List.of("spring.kafka.bootstrap-servers", EmbeddedKafkaBroker.SPRING_EMBEDDED_KAFKA_BROKERS);
    private static final Map<String, String> savedProperties = new HashMap<>();

    private static EmbeddedKafkaBroker broker;
    private static KafkaTemplate<String, String> template;

    private KafkaMessageListenerContainer<String, String> container;
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @BeforeAll
    static void startBroker() {
        BROKER_PROPERTIES.forEach(key -> savedProperties.put(key, System.getProperty(key)));
        broker = new EmbeddedKafkaKraftBroker(1, 1,
                INVALID_TOPIC, INVALID_TOPIC + "-dlt", TRANSIENT_TOPIC, TRANSIENT_TOPIC + "-dlt");
        broker.afterPropertiesSet();
        Map<String, Object> producerProps = KafkaTestUtils.producerProps(broker);
        producerProps.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        producerProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        template = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(producerProps));
    }

    @AfterAll
    static void stopBroker() {
        try {
            if (broker != null) {
                broker.destroy();
            }
        } finally {
            savedProperties.forEach((key, value) -> {
                if (value == null) {
                    System.clearProperty(key);
                } else {
                    System.setProperty(key, value);
                }
            });
        }
    }

    @AfterEach
    void stopContainer() {
        if (container != null) {
            container.stop();
        }
    }

    @Test
    @DisplayName("형식_오류는_한번만_시도하고_원문과_키를_DLT로_보낸_뒤_카운터를_올리고_오프셋을_넘긴다")
    void invalidMessage_goesToDltWithoutRetry() {
        AtomicInteger attempts = new AtomicInteger();
        startContainer(INVALID_TOPIC, record -> {
            attempts.incrementAndGet();
            throw new BusinessException(ErrorCode.INVALID_EVENT_MESSAGE, "eventId 없음");
        });

        template.send(INVALID_TOPIC, "5", "{\"challengeId\":5}");

        try (Consumer<String, String> dltConsumer = dltConsumer("dlt-reader-invalid")) {
            broker.consumeFromAnEmbeddedTopic(dltConsumer, INVALID_TOPIC + "-dlt");
            ConsumerRecord<String, String> dlt =
                    KafkaTestUtils.getSingleRecord(dltConsumer, INVALID_TOPIC + "-dlt", Duration.ofSeconds(10));

            assertThat(dlt.value()).isEqualTo("{\"challengeId\":5}");
            assertThat(dlt.key()).isEqualTo("5");
            assertThat(new String(dlt.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC).value(),
                    StandardCharsets.UTF_8)).isEqualTo(INVALID_TOPIC);
        }
        await().atMost(AWAIT).untilAsserted(() -> assertThat(
                registry.get("routinely.kafka.dlt").tag("topic", INVALID_TOPIC).counter().count()).isEqualTo(1.0));
        // DLT 발행이 성공했으니 원래 레코드(오프셋 0)를 넘겨 다음 위치 1이 커밋되어야 한다
        await().atMost(AWAIT).untilAsserted(() -> assertThat(committedOffset(INVALID_TOPIC)).isEqualTo(1L));
        assertThat(attempts.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("일시_장애는_백오프_뒤_재시도해_성공하면_DLT로_보내지_않는다")
    void transientFailure_retriesAndSucceeds() {
        AtomicInteger attempts = new AtomicInteger();
        startContainer(TRANSIENT_TOPIC, record -> {
            if (attempts.incrementAndGet() == 1) {
                throw new QueryTimeoutException("db down");
            }
        });

        template.send(TRANSIENT_TOPIC, "7", "{\"eventId\":\"evt-1\"}");

        try (Consumer<String, String> dltConsumer = dltConsumer("dlt-reader-transient")) {
            broker.consumeFromAnEmbeddedTopic(dltConsumer, TRANSIENT_TOPIC + "-dlt");
            // 첫 백오프는 1초 — 그 뒤 두 번째 시도가 성공해야 한다
            assertThat(KafkaTestUtils.getRecords(dltConsumer, Duration.ofSeconds(5)).count()).isZero();
        }
        await().atMost(AWAIT).untilAsserted(() -> assertThat(attempts.get()).isEqualTo(2));
        await().atMost(AWAIT).untilAsserted(() -> assertThat(committedOffset(TRANSIENT_TOPIC)).isEqualTo(1L));
        assertThat(registry.find("routinely.kafka.dlt").counter()).isNull();
    }

    private void startContainer(String topic, MessageListener<String, String> listener) {
        Map<String, Object> consumerProps = KafkaTestUtils.consumerProps(broker, "group-" + topic, false);
        consumerProps.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        ContainerProperties properties = new ContainerProperties(topic);
        properties.setAckMode(ContainerProperties.AckMode.RECORD);
        properties.setMessageListener(listener);
        container = new KafkaMessageListenerContainer<>(new DefaultKafkaConsumerFactory<>(consumerProps), properties);
        container.setCommonErrorHandler(new KafkaConsumerErrorConfig().kafkaErrorHandler(template, registry));
        container.start();
        ContainerTestUtils.waitForAssignment(container, 1);
    }

    /** 컨테이너 그룹이 파티션 0에 커밋한 오프셋. 아직 없으면 null. */
    private Long committedOffset(String topic) throws Exception {
        OffsetAndMetadata committed =
                KafkaTestUtils.getCurrentOffset(broker.getBrokersAsString(), "group-" + topic, topic, 0);
        return committed == null ? null : committed.offset();
    }

    private Consumer<String, String> dltConsumer(String group) {
        Map<String, Object> props = KafkaTestUtils.consumerProps(broker, group, false);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        return new DefaultKafkaConsumerFactory<String, String>(props).createConsumer();
    }
}
