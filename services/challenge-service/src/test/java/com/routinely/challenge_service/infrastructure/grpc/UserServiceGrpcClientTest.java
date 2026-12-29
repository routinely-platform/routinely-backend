package com.routinely.challenge_service.infrastructure.grpc;

import com.routinely.proto.user.UserGrpcServiceGrpc.UserGrpcServiceBlockingStub;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;

import java.time.Duration;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** 정상 · 장애 · 서킷 동작은 실제 gRPC로 보는 {@code ChallengeUserNameApiTest}에 있다. */
@DisplayName("UserServiceGrpcClient")
class UserServiceGrpcClientTest {

    @Test
    @DisplayName("조회할 사용자가 없으면 호출하지 않는다")
    void getProfiles_empty_doesNotCall() {
        UserGrpcServiceBlockingStub stub = mock(UserGrpcServiceBlockingStub.class);
        CircuitBreakerFactory<?, ?> circuitBreakerFactory = mock(CircuitBreakerFactory.class);

        assertThat(new UserServiceGrpcClient(stub, circuitBreakerFactory).getProfiles(Set.of())).isEmpty();

        verifyNoInteractions(stub, circuitBreakerFactory);
    }

    @Test
    @DisplayName("호출 기한은 1초다 — 게이트웨이 한도(3초)에서 DB · Redis 몫을 남긴다")
    void deadline_isOneSecond() {
        assertThat(UserServiceGrpcClient.GRPC_DEADLINE).isEqualTo(Duration.ofSeconds(1));
    }
}
