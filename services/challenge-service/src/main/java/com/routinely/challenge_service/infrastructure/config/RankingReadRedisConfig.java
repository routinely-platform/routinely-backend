package com.routinely.challenge_service.infrastructure.config;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration.LettuceClientConfigurationBuilder;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/**
 * 랭킹 <b>조회</b> 전용 Redis 연결(#153). 접속 정보는 기본 연결과 같고 기다리는 시간만 짧다.
 *
 * <p>랭킹 조회는 Redis가 실패하면 DB로 내려간다. 기본 타임아웃(60초)이면 Redis가 응답 없이 멈췄을 때
 * 그 경로에 닿기 전에 게이트웨이가 3초에 끊는다. 반대로 하루 한 번 자정에 도는 상태 전이의 ShedLock과 랭킹 반영은
 * 짧게 포기하면 손해라 기본 연결을 그대로 쓴다.
 *
 * <p>이 타임아웃은 연결 시도와 명령에만 걸린다. 연결을 만드는 락에서 기다리는 시간은
 * {@code ChallengeRankingRedisRepository}의 TimeLimiter가 제한한다.
 *
 * <p>{@code defaultCandidate = false} — 이름을 지정한 곳에만 주입되고, Boot 기본 Redis 빈의 자동 구성을 막지 않는다.
 */
@Configuration
public class RankingReadRedisConfig {

    public static final String RANKING_READ_REDIS_TEMPLATE = "rankingReadRedisTemplate";
    static final Duration TIMEOUT = Duration.ofMillis(200);

    @Bean(defaultCandidate = false)
    LettuceConnectionFactory rankingReadRedisConnectionFactory(LettuceConnectionFactory defaultFactory) {
        LettuceClientConfigurationBuilder client = LettuceClientConfiguration.builder()
                .commandTimeout(TIMEOUT)
                .clientOptions(ClientOptions.builder()
                        .socketOptions(SocketOptions.builder().connectTimeout(TIMEOUT).build())
                        .timeoutOptions(TimeoutOptions.enabled())
                        .build());
        // 스레드 · 관측 설정을 기본 연결과 공유한다
        defaultFactory.getClientConfiguration().getClientResources().ifPresent(client::clientResources);
        if (defaultFactory.getClientConfiguration().isUseSsl()) {
            client.useSsl();
        }
        return new LettuceConnectionFactory(defaultFactory.getStandaloneConfiguration(), client.build());
    }

    @Bean(name = RANKING_READ_REDIS_TEMPLATE, defaultCandidate = false)
    StringRedisTemplate rankingReadRedisTemplate(
            @Qualifier("rankingReadRedisConnectionFactory") LettuceConnectionFactory connectionFactory) {
        return new StringRedisTemplate(connectionFactory);
    }
}
