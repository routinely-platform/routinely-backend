package com.routinely.challenge_service.infrastructure.config;

import com.routinely.challenge_service.infrastructure.redis.ChallengeRankingRedisRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.routinely.challenge_service.infrastructure.config.RankingReadRedisConfig.RANKING_READ_REDIS_TEMPLATE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 랭킹 조회만 짧게 기다리고, 나머지 Redis 사용처는 기본 연결을 그대로 쓰는지 확인한다(#153). */
@DisplayName("랭킹 조회 전용 Redis 연결")
class RankingReadRedisConfigTest {

    private static final int REDIS_PORT = 6379;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
            .withUserConfiguration(RankingReadRedisConfig.class, ShedLockConfig.class, ChallengeRankingRedisRepository.class)
            // 여기서는 연결의 타임아웃만 본다. TimeLimiter(기본 1초)가 먼저 끊지 않는다
            .withBean(CircuitBreakerFactory.class, () -> new Resilience4JCircuitBreakerFactory(
                    CircuitBreakerRegistry.ofDefaults(), TimeLimiterRegistry.ofDefaults(), null));

    @Test
    @DisplayName("Boot 기본 Redis 빈이 그대로 남고 타임아웃은 60초다. 랭킹 조회 연결만 200ms다")
    void onlyReadConnection_hasShortTimeout() {
        runner.withPropertyValues("spring.data.redis.host=redis.test", "spring.data.redis.port=6390",
                "spring.data.redis.password=secret", "spring.data.redis.database=3").run(context -> {
            LettuceConnectionFactory defaults = context.getBean("redisConnectionFactory", LettuceConnectionFactory.class);
            StringRedisTemplate read = context.getBean(RANKING_READ_REDIS_TEMPLATE, StringRedisTemplate.class);
            LettuceConnectionFactory readFactory = (LettuceConnectionFactory) read.getConnectionFactory();

            assertThat(defaults.getClientConfiguration().getCommandTimeout()).isEqualTo(Duration.ofSeconds(60));
            assertThat(readFactory.getClientConfiguration().getCommandTimeout()).isEqualTo(Duration.ofMillis(200));
            assertThat(context.getBean("stringRedisTemplate", StringRedisTemplate.class).getConnectionFactory()).isSameAs(defaults);

            // 접속 정보는 기본 연결과 같다
            assertThat(readFactory.getHostName()).isEqualTo("redis.test");
            assertThat(readFactory.getPort()).isEqualTo(6390);
            assertThat(readFactory.getPassword()).isEqualTo("secret");
            assertThat(readFactory.getDatabase()).isEqualTo(3);
        });
    }

    @Test
    @DisplayName("Redis가 1초 멈추면 랭킹 조회는 바로 포기하고, 랭킹 반영과 ShedLock은 기다렸다가 성공한다")
    void redisPaused_readFailsFast_whileWriteAndLockWait() {
        try (GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(REDIS_PORT)) {
            redis.start();
            runner.withPropertyValues("spring.data.redis.host=" + redis.getHost(),
                    "spring.data.redis.port=" + redis.getMappedPort(REDIS_PORT)).run(context -> {
                ChallengeRankingRedisRepository ranking = context.getBean(ChallengeRankingRedisRepository.class);
                LockProvider lockProvider = context.getBean(LockProvider.class);
                ranking.updateScore(7L, 42L, 3);
                assertThat(ranking.findScore(7L, 42L)).isEqualTo(3.0);

                String containerId = redis.getContainerId();
                redis.getDockerClient().pauseContainerCmd(containerId).exec();
                CompletableFuture<Void> resume = CompletableFuture.runAsync(
                        () -> redis.getDockerClient().unpauseContainerCmd(containerId).exec(),
                        CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS));

                long startedAt = System.nanoTime();
                assertThatThrownBy(() -> ranking.findScore(7L, 42L)).isInstanceOf(DataAccessException.class);
                assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofMillis(800));

                assertThat(lockProvider.lock(new LockConfiguration(
                        Instant.now(), "challenge-status-transition", Duration.ofMinutes(5), Duration.ZERO))).isPresent();
                ranking.updateScore(7L, 42L, 4);

                resume.join();
                assertThat(ranking.findScore(7L, 42L)).isEqualTo(4.0);
            });
        }
    }
}
