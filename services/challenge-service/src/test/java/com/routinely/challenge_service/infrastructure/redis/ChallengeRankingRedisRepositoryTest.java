package com.routinely.challenge_service.infrastructure.redis;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;

import static com.routinely.challenge_service.infrastructure.redis.ChallengeRankingRedisRepository.READ_CIRCUIT_BREAKER_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("챌린지 랭킹 Redis 리포지토리")
class ChallengeRankingRedisRepositoryTest {

    private final CircuitBreakerRegistry circuitBreakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
            .slidingWindowSize(10).minimumNumberOfCalls(5).permittedNumberOfCallsInHalfOpenState(3).build());
    private final TimeLimiterRegistry timeLimiters = TimeLimiterRegistry.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofMillis(200)).cancelRunningFuture(false).build());

    private final StringRedisTemplate defaultRedis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ZSetOperations<String, String> defaultZset = mock(ZSetOperations.class);
    private final StringRedisTemplate readRedis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ZSetOperations<String, String> readZset = mock(ZSetOperations.class);

    private ChallengeRankingRedisRepository repository;

    @BeforeEach
    void setUp() {
        when(defaultRedis.opsForZSet()).thenReturn(defaultZset);
        when(readRedis.opsForZSet()).thenReturn(readZset);
        repository = new ChallengeRankingRedisRepository(defaultRedis, readRedis,
                new Resilience4JCircuitBreakerFactory(circuitBreakers, timeLimiters, null));
    }

    @Test
    @DisplayName("100보다 큰 점수도 양의 무한대까지 조회하고 동점은 제외한다")
    void ranking_aboveHundred_hasNoRateCeiling() {
        when(readZset.count("ranking:7", Math.nextUp(150.0), Double.POSITIVE_INFINITY)).thenReturn(2L);

        repository.findByScoreGreaterThanOrEqualWithScores(7L, 150);

        assertThat(repository.countGreaterThanScore(7L, 150)).isEqualTo(2);
        verify(readZset).rangeByScoreWithScores("ranking:7", 150, Double.POSITIVE_INFINITY);
    }

    @Test
    @DisplayName("조회가 한도를 넘게 걸리면 기다리지 않고 DataAccessException으로 포기한다")
    void read_exceedsTimeLimit_throwsDataAccessException() {
        CountDownLatch release = new CountDownLatch(1);
        when(readZset.zCard("ranking:7")).thenAnswer(invocation -> {
            release.await();
            return 1L;
        });

        try {
            assertThatThrownBy(() -> repository.countMembers(7L)).isInstanceOf(DataAccessResourceFailureException.class);
        } finally {
            release.countDown();
        }
    }

    @Test
    @DisplayName("다섯 번 실패하면 서킷이 열려 Redis를 부르지 않는다. 갱신은 계속되고, 시험 조회가 성공하면 닫힌다")
    void read_circuitOpen_skipsRedisAndRecovers() {
        doThrow(new QueryTimeoutException("무응답")).when(readZset).score("ranking:7", "42");
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> repository.findScore(7L, 42L)).isInstanceOf(QueryTimeoutException.class);
        }
        CircuitBreaker breaker = circuitBreakers.circuitBreaker(READ_CIRCUIT_BREAKER_NAME);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        clearInvocations(readRedis, readZset);
        assertThatThrownBy(() -> repository.findScore(7L, 42L)).isInstanceOf(DataAccessResourceFailureException.class);
        verifyNoInteractions(readRedis, readZset);

        repository.updateScore(7L, 42L, 3);
        verify(defaultZset).add("ranking:7", "42", 3);

        breaker.transitionToHalfOpenState();
        doReturn(3.0).when(readZset).score("ranking:7", "42");
        for (int i = 0; i < 3; i++) {
            assertThat(repository.findScore(7L, 42L)).isEqualTo(3.0);
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }
}
