package com.routinely.challenge_service.infrastructure.redis;

import com.routinely.challenge_service.infrastructure.config.RankingReadRedisConfig;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.stereotype.Repository;

import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * 챌린지 랭킹 Redis ZSET 접근 리포지토리.
 *
 * <p>key: {@code ranking:{challengeId}} / member: {@code userId} / score: 인정 횟수(accepted_count). (ADR-0028)
 * 점수는 증분(+1)이 아니라 절대값으로 갱신(ZADD)하므로, 같은 인정 횟수로 여러 번 덮어써도 결과가 동일하다.
 *
 * <p>조회는 ZREVRANGE/ZCOUNT(인정 횟수 내림차순)로 처리한다.
 * Redis 장애 시 예외를 전파하며, 조회 측은 {@code challenge_member_summary} fallback으로,
 * 갱신 측(스케줄러)은 Inbox 재시도로 최종 일관성을 회복한다.
 *
 * <p>조회는 서킷 · TimeLimiter({@value #READ_CIRCUIT_BREAKER_NAME})로 감싼다. 연결이 아직 없으면 요청들이 연결을 만드는 락에서
 * 한 줄로 서는데, 명령 타임아웃은 그 대기를 제한하지 못한다. TimeLimiter가 락 대기까지 끊고, 서킷이 열리면 Redis를 부르지 않는다.
 * 갱신 · 삭제는 기다렸다가 성공하는 편이 나아 감싸지 않는다.
 */
@Repository
public class ChallengeRankingRedisRepository {

    static final String READ_CIRCUIT_BREAKER_NAME = "ranking-redis-cb";
    private static final String KEY_PREFIX = "ranking:";

    private final StringRedisTemplate redisTemplate;
    /** 조회 전용 — 빨리 포기하고 DB로 내려가도록 타임아웃이 짧다(#153). 반영 · 삭제는 기본 연결을 쓴다. */
    private final StringRedisTemplate readRedisTemplate;
    private final CircuitBreakerFactory<?, ?> circuitBreakerFactory;

    public ChallengeRankingRedisRepository(
            StringRedisTemplate redisTemplate,
            @Qualifier(RankingReadRedisConfig.RANKING_READ_REDIS_TEMPLATE) StringRedisTemplate readRedisTemplate,
            CircuitBreakerFactory<?, ?> circuitBreakerFactory) {
        this.redisTemplate = redisTemplate;
        this.readRedisTemplate = readRedisTemplate;
        this.circuitBreakerFactory = circuitBreakerFactory;
    }

    /** 인정 횟수을 절대값으로 갱신한다 (ZADD). */
    public void updateScore(Long challengeId, Long userId, double acceptedCount) {
        redisTemplate.opsForZSet().add(key(challengeId), String.valueOf(userId), acceptedCount);
    }

    /** 멤버를 랭킹에서 제거한다 (ZREM). */
    public void remove(Long challengeId, Long userId) {
        redisTemplate.opsForZSet().remove(key(challengeId), String.valueOf(userId));
    }

    /** 챌린지의 랭킹 키를 통째로 지운다 (DEL). 하드 삭제 커밋 뒤에만 부른다. */
    public void deleteRanking(Long challengeId) {
        redisTemplate.delete(key(challengeId));
    }

    /** 인정 횟수 내림차순 상위 {@code limit}명을 점수와 함께 조회한다 (ZREVRANGE WITHSCORES). */
    public Set<TypedTuple<String>> findTopWithScores(Long challengeId, int limit) {
        return read(() -> readRedisTemplate.opsForZSet()
                .reverseRangeWithScores(key(challengeId), 0, limit - 1L));
    }

    /**
     * 점수 구간에 속한 멤버를 조회한다. 동점자 보조 정렬은 DB fallback과 맞추기 위해
     * application layer에서 {@code acceptedCount DESC, lastCompletedAt ASC, userId ASC}로 수행한다.
     */
    public Set<TypedTuple<String>> findByScoreGreaterThanOrEqualWithScores(Long challengeId, double min) {
        return read(() -> readRedisTemplate.opsForZSet()
                .rangeByScoreWithScores(key(challengeId), min, Double.POSITIVE_INFINITY));
    }

    /** 해당 사용자의 점수 (ZSCORE). 미등록 시 {@code null}. */
    public Double findScore(Long challengeId, Long userId) {
        return read(() -> readRedisTemplate.opsForZSet().score(key(challengeId), String.valueOf(userId)));
    }

    /**
     * 공동 등수 계산용 — 특정 인정 횟수보다 높은 점수를 가진 멤버 수를 센다.
     * Redis ZCOUNT는 inclusive range라 다음 표현 가능한 double 값을 하한으로 사용해 동점을 제외한다.
     */
    public long countGreaterThanScore(Long challengeId, double acceptedCount) {
        Long count = read(() -> readRedisTemplate.opsForZSet()
                .count(key(challengeId), Math.nextUp(acceptedCount), Double.POSITIVE_INFINITY));
        return count != null ? count : 0L;
    }

    /** 랭킹에 등록된 전체 멤버 수 (ZCARD). */
    public long countMembers(Long challengeId) {
        Long count = read(() -> readRedisTemplate.opsForZSet().zCard(key(challengeId)));
        return count != null ? count : 0L;
    }

    private <T> T read(Supplier<T> query) {
        return circuitBreakerFactory.create(READ_CIRCUIT_BREAKER_NAME).run(query, cause -> {
            throw toReadFailure(cause);
        });
    }

    /** 시간 초과 · 서킷 OPEN도 Redis 장애와 같은 {@code DataAccessException}으로 알려 호출 측이 DB로 내려가게 한다. */
    private static RuntimeException toReadFailure(Throwable cause) {
        if (cause instanceof TimeoutException || cause instanceof CallNotPermittedException) {
            return new DataAccessResourceFailureException("랭킹 Redis 조회를 포기했습니다.", cause);
        }
        if (cause instanceof Error error) {
            throw error;
        }
        return cause instanceof RuntimeException e ? e : new IllegalStateException(cause);
    }

    private String key(Long challengeId) {
        return KEY_PREFIX + challengeId;
    }
}
