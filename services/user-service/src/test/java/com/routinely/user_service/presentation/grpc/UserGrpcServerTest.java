package com.routinely.user_service.presentation.grpc;

import com.routinely.proto.user.GetUsersRequest;
import com.routinely.proto.user.GetUsersResponse;
import com.routinely.proto.user.UserGrpcServiceGrpc;
import com.routinely.proto.user.UserStatus;
import com.routinely.proto.user.UserSummary;
import com.routinely.user_service.domain.ProfileImage;
import com.routinely.user_service.domain.User;
import com.routinely.user_service.domain.UserRepository;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;
import org.springframework.test.context.ActiveProfiles;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** 실제 포트로 띄운 서버에 RPC를 보내 {@code GetUsers} 계약을 확인한다(#153). DB는 PostgreSQL이다. */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@ActiveProfiles("test")
@DisplayName("GetUsers gRPC 계약")
class UserGrpcServerTest {

    private static final long UNKNOWN_ID = 9_999_999L;

    @Autowired GrpcServerLifecycle grpcServer;
    @Autowired UserRepository users;
    @Autowired EntityManagerFactory entityManagerFactory;

    private ManagedChannel channel;
    private UserGrpcServiceGrpc.UserGrpcServiceBlockingStub stub;

    @BeforeEach
    void setUp() {
        users.deleteAll();
        channel = ManagedChannelBuilder.forAddress("localhost", grpcServer.getPort()).usePlaintext().build();
        stub = UserGrpcServiceGrpc.newBlockingStub(channel);
    }

    @AfterEach
    void tearDown() {
        channel.shutdownNow();
        users.deleteAll();
    }

    @Test
    @DisplayName("활성 · 이미지 없음 · 탈퇴 · 없는 ID를 상태로 구분하고, 탈퇴자의 닉네임과 이미지는 싣지 않는다")
    void getUsers_distinguishesStatuses() {
        Long withImage = save("이미지있음", "https://cdn.test/a.png", true);
        Long withoutImage = save("이미지없음", null, true);
        Long withdrawn = save("탈퇴한이름", "https://cdn.test/b.png", false);

        Map<Long, UserSummary> result = byId(call(withImage, withoutImage, withdrawn, UNKNOWN_ID));

        assertThat(result).hasSize(4);
        assertThat(result.get(withImage)).satisfies(user -> {
            assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
            assertThat(user.getNickname()).isEqualTo("이미지있음");
            assertThat(user.getProfileImageUrl()).isEqualTo("https://cdn.test/a.png");
        });
        assertThat(result.get(withoutImage)).satisfies(user -> {
            assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
            assertThat(user.getNickname()).isEqualTo("이미지없음");
            assertThat(user.hasProfileImageUrl()).isFalse();
        });
        assertThat(result.get(withdrawn)).satisfies(user -> {
            assertThat(user.getStatus()).isEqualTo(UserStatus.WITHDRAWN);
            assertThat(user.hasNickname()).isFalse();
            assertThat(user.hasProfileImageUrl()).isFalse();
        });
        assertThat(result.get(UNKNOWN_ID)).satisfies(user -> {
            assertThat(user.getStatus()).isEqualTo(UserStatus.NOT_FOUND);
            assertThat(user.hasNickname()).isFalse();
        });
    }

    @Test
    @DisplayName("빈 목록은 OK와 빈 응답이다")
    void getUsers_emptyRequest_returnsEmpty() {
        assertThat(call().getUsersList()).isEmpty();
    }

    @Test
    @DisplayName("중복 ID는 한 번만 돌려준다")
    void getUsers_duplicateIds_returnedOnce() {
        Long id = save("중복", null, true);

        assertThat(call(id, id, id).getUsersList()).singleElement()
                .extracting(UserSummary::getUserId).isEqualTo(id);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    @DisplayName("0 이하 ID가 하나라도 있으면 요청 전체를 INVALID_ARGUMENT로 거절한다")
    void getUsers_nonPositiveId_rejected(long invalidId) {
        assertInvalidArgument(1, invalidId);
    }

    @Test
    @DisplayName("상한은 중복을 제거한 뒤 센다 — 100명은 받고 101명은 INVALID_ARGUMENT다")
    void getUsers_limitCountedAfterDeduplication() {
        long[] hundred = LongStream.rangeClosed(1, 100).toArray();
        long[] hundredTwice = LongStream.concat(Arrays.stream(hundred), Arrays.stream(hundred)).toArray();

        assertThat(call(hundredTwice).getUsersCount()).isEqualTo(100);
        assertInvalidArgument(LongStream.rangeClosed(1, 101).toArray());
    }

    @Test
    @DisplayName("사용자가 여러 명이어도 쿼리는 한 번이다")
    void getUsers_manyUsers_singleQuery() {
        long[] ids = LongStream.rangeClosed(1, 20).map(i -> save("사용자" + i, null, true)).toArray();
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        assertThat(call(ids).getUsersCount()).isEqualTo(20);

        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
    }

    private GetUsersResponse call(long... ids) {
        return stub.getUsers(request(ids));
    }

    private void assertInvalidArgument(long... ids) {
        StatusRuntimeException error =
                catchThrowableOfType(StatusRuntimeException.class, () -> stub.getUsers(request(ids)));
        assertThat(error.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT);
    }

    private static GetUsersRequest request(long... ids) {
        List<Long> boxed = Arrays.stream(ids).boxed().toList();
        return GetUsersRequest.newBuilder().addAllUserIds(boxed).build();
    }

    private static Map<Long, UserSummary> byId(GetUsersResponse response) {
        return response.getUsersList().stream()
                .collect(Collectors.toMap(UserSummary::getUserId, Function.identity()));
    }

    private Long save(String nickname, String imageUrl, boolean active) {
        User user = User.createUser(nickname + "@routinely.test", "hash", nickname);
        if (imageUrl != null) {
            user.changeProfileImage(ProfileImage.of(imageUrl, "key"));
        }
        if (!active) {
            user.deactivate();
        }
        return users.saveAndFlush(user).getId();
    }
}
