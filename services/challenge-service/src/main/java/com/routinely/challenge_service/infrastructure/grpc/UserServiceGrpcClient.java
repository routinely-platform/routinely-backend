package com.routinely.challenge_service.infrastructure.grpc;

import com.routinely.challenge_service.application.dto.UserProfile;
import com.routinely.proto.user.GetUsersRequest;
import com.routinely.proto.user.UserGrpcServiceGrpc;
import com.routinely.proto.user.UserSummary;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * user-service 사용자 이름 조회(#153).
 *
 * <p>요청마다 배치로 한 번 호출한다. 캐시와 재시도는 두지 않는다 — 최대 정원(20명)을 기본 키로 한 번에 읽어 비용이 작고,
 * 캐시는 옛 이름과 탈퇴 반영 지연을 만든다.
 */
@Slf4j
@Component
public class UserServiceGrpcClient {

    /** 게이트웨이의 challenge-service 응답 한도(3초) 안에 DB · Redis 조회까지 끝나도록 짧게 둔다. */
    static final Duration GRPC_DEADLINE = Duration.ofSeconds(1);
    static final String CIRCUIT_BREAKER_NAME = "user-service-cb";

    private final UserGrpcServiceGrpc.UserGrpcServiceBlockingStub userStub;
    private final CircuitBreakerFactory<?, ?> circuitBreakerFactory;

    public UserServiceGrpcClient(UserGrpcServiceGrpc.UserGrpcServiceBlockingStub userStub,
                                 CircuitBreakerFactory<?, ?> circuitBreakerFactory) {
        this.userStub = userStub;
        this.circuitBreakerFactory = circuitBreakerFactory;
    }

    /**
     * 사용자별 이름 · 이미지를 돌려준다. 호출 실패 · 서킷 OPEN이면 <b>예외 없이 빈 맵</b>이다(fail-open) —
     * 이름은 부가 정보라 랭킹 · 멤버 목록 본문을 막지 않는다. 실패를 탈퇴로 표시하지 않는다.
     */
    public Map<Long, UserProfile> getProfiles(Set<Long> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return circuitBreakerFactory.create(CIRCUIT_BREAKER_NAME)
                .run(() -> fetchProfiles(userIds), this::failOpen);
    }

    private Map<Long, UserProfile> fetchProfiles(Set<Long> userIds) {
        return userStub
                .withDeadlineAfter(GRPC_DEADLINE.toMillis(), TimeUnit.MILLISECONDS)
                .getUsers(GetUsersRequest.newBuilder().addAllUserIds(userIds).build())
                .getUsersList().stream()
                .collect(Collectors.toMap(UserSummary::getUserId, UserServiceGrpcClient::toProfile));
    }

    private static UserProfile toProfile(UserSummary user) {
        return switch (user.getStatus()) {
            case ACTIVE -> new UserProfile(
                    user.getNickname(), user.hasProfileImageUrl() ? user.getProfileImageUrl() : null, false);
            case WITHDRAWN -> UserProfile.WITHDRAWN;
            case NOT_FOUND -> {
                // 멤버 행은 있는데 사용자가 없다 — 데이터 이상이라 남긴다
                log.warn("user-service에 없는 사용자입니다. userId={}", user.getUserId());
                yield UserProfile.UNKNOWN;
            }
            case USER_STATUS_UNSPECIFIED, UNRECOGNIZED -> UserProfile.UNKNOWN;
        };
    }

    private Map<Long, UserProfile> failOpen(Throwable throwable) {
        log.warn("사용자 이름 조회 실패 — 이름 없이 응답합니다. cause={}", throwable.toString());
        return Map.of();
    }
}
