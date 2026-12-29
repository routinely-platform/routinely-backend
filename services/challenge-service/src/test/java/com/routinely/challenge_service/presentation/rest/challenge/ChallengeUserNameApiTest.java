package com.routinely.challenge_service.presentation.rest.challenge;

import com.routinely.challenge_service.application.ChallengeProfileQueryService;
import com.routinely.challenge_service.domain.challenge.Challenge;
import com.routinely.challenge_service.domain.challenge.ChallengeRepository;
import com.routinely.challenge_service.domain.challenge.ChallengeRoutineDefinition;
import com.routinely.challenge_service.domain.member.ChallengeMember;
import com.routinely.challenge_service.domain.member.ChallengeMemberRepository;
import com.routinely.challenge_service.domain.summary.ChallengeMemberSummary;
import com.routinely.challenge_service.domain.summary.ChallengeMemberSummaryRepository;
import com.routinely.challenge_service.infrastructure.grpc.FakeUserGrpcServer;
import com.routinely.challenge_service.infrastructure.grpc.FakeUserGrpcServer.Mode;
import com.routinely.challenge_service.infrastructure.grpc.UserServiceGrpcClient;
import com.routinely.core.schedule.ScheduleType;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 랭킹 · 멤버 목록에 이름을 붙이는 흐름 전체(#153) — 컨트롤러부터 PostgreSQL · 실제 gRPC 호출까지.
 *
 * <p>Redis는 이 클래스 내내 <b>연결은 받지만 답하지 않는 상태</b>다. 그래서 모든 랭킹 테스트가 DB fallback을 타고,
 * 장애 테스트는 Redis와 user-service가 함께 멈춘 최악의 경우를 잰다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:tc:postgresql:17-alpine:///challenge_user_name_db",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect"
})
@ActiveProfiles("test")
@DisplayName("랭킹 · 멤버 목록의 사용자 이름 (#153)")
class ChallengeUserNameApiTest {

    /** 게이트웨이의 challenge-service 응답 한도 */
    private static final Duration GATEWAY_LIMIT = Duration.ofSeconds(3);
    private static final String CIRCUIT_BREAKER = "user-service-cb";
    private static final String RANKING_REDIS_CIRCUIT_BREAKER = "ranking-redis-cb";
    private static final LocalDateTime JOINED = LocalDateTime.of(2026, 6, 1, 9, 0);

    private static final long LEADER = 1L;
    private static final long FIRST = 2L;
    private static final long SECOND = 3L;
    private static final long OUTSIDER = 99L;

    private static final FakeUserGrpcServer USER_SERVICE = new FakeUserGrpcServer();
    private static final ServerSocket SILENT_REDIS = openSilentSocket();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.grpc.client.channels.user-service.address", () -> "static://localhost:" + USER_SERVICE.port());
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", SILENT_REDIS::getLocalPort);
    }

    @AfterAll
    static void stop() throws IOException {
        USER_SERVICE.stop();
        SILENT_REDIS.close();
    }

    @Autowired WebApplicationContext webApplicationContext;
    @Autowired ChallengeRepository challenges;
    @Autowired ChallengeMemberRepository members;
    @Autowired ChallengeMemberSummaryRepository summaries;
    @Autowired CircuitBreakerRegistry circuitBreakers;
    @Autowired CircuitBreakerFactory<?, ?> circuitBreakerFactory;
    @Autowired ChallengeProfileQueryService profileQueryService;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean UserServiceGrpcClient userServiceGrpcClient;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        circuitBreakers.circuitBreaker(CIRCUIT_BREAKER).reset();
        circuitBreakers.circuitBreaker(RANKING_REDIS_CIRCUIT_BREAKER).reset();
        USER_SERVICE.reset();
        USER_SERVICE.active(LEADER, "방장", "https://cdn.test/leader.png");
        USER_SERVICE.active(FIRST, "첫째", null);
        USER_SERVICE.active(SECOND, "둘째", null);
    }

    // ── 랭킹 ──

    @Test
    @DisplayName("상위 목록 밖에 있는 내 순위에도 이름이 붙고, 두 사람을 배치 한 번으로 조회한다")
    void ranking_fillsNames_includingMyRankingOutsideTop() throws Exception {
        long id = challengeWithThreeMembers();
        score(id, LEADER, 5);
        score(id, FIRST, 3);
        score(id, SECOND, 1);

        ranking(id, SECOND, 1).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rankings", hasSize(1)))
                .andExpect(jsonPath("$.data.rankings[0].userId").value(LEADER))
                .andExpect(jsonPath("$.data.rankings[0].nickname").value("방장"))
                .andExpect(jsonPath("$.data.rankings[0].profileImageUrl").value("https://cdn.test/leader.png"))
                .andExpect(jsonPath("$.data.rankings[0].withdrawn").value(false))
                .andExpect(jsonPath("$.data.rankings[0].rank").value(1))
                .andExpect(jsonPath("$.data.rankings[0].acceptedCount").value(5))
                .andExpect(jsonPath("$.data.rankings[0].isMe").value(false))
                .andExpect(jsonPath("$.data.myRanking.nickname").value("둘째"))
                .andExpect(jsonPath("$.data.myRanking.profileImageUrl").value(nullValue()))
                .andExpect(jsonPath("$.data.myRanking.rank").value(3))
                .andExpect(jsonPath("$.data.totalMembers").value(3));

        assertThat(USER_SERVICE.requests()).singleElement()
                .satisfies(ids -> assertThat(ids).containsExactlyInAnyOrder(LEADER, SECOND));
    }

    @Test
    @DisplayName("탈퇴한 사용자만 withdrawn=true다. 없는 사용자는 이름만 비고 탈퇴로 표시하지 않는다")
    void ranking_withdrawnAndUnknownUsers() throws Exception {
        long id = challengeWithThreeMembers();
        score(id, LEADER, 5);
        score(id, FIRST, 3);
        score(id, SECOND, 1);
        USER_SERVICE.reset();
        USER_SERVICE.active(LEADER, "방장", null);
        USER_SERVICE.withdrawn(FIRST);

        ranking(id, LEADER, 3).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rankings[1].nickname").value(nullValue()))
                .andExpect(jsonPath("$.data.rankings[1].withdrawn").value(true))
                .andExpect(jsonPath("$.data.rankings[2].nickname").value(nullValue()))
                .andExpect(jsonPath("$.data.rankings[2].withdrawn").value(false));
    }

    // ── 멤버 목록 ──

    @Test
    @DisplayName("활성 멤버를 참여순(같으면 id순)으로 돌려주고, 나갔거나 강퇴된 멤버는 뺀다")
    void members_activeOnly_inJoinOrder() throws Exception {
        Challenge challenge = saveChallenge();
        members.saveAndFlush(ChallengeMember.createLeader(challenge, LEADER, JOINED.plusDays(2)));
        members.saveAndFlush(ChallengeMember.createMember(challenge, SECOND, JOINED));
        members.saveAndFlush(ChallengeMember.createMember(challenge, FIRST, JOINED));
        ChallengeMember left = ChallengeMember.createMember(challenge, 4L, JOINED);
        left.leave(JOINED.plusDays(1));
        members.saveAndFlush(left);
        members.saveAndFlush(ChallengeMember.createMember(challenge, 5L, JOINED));
        jdbc.update("UPDATE challenge_members SET status = 'EXPELLED', left_at = joined_at WHERE challenge_id = ? AND user_id = 5", challenge.getId());

        members(challenge.getId(), LEADER).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].userId", contains((int) SECOND, (int) FIRST, (int) LEADER)))
                .andExpect(jsonPath("$.data[*].nickname", contains("둘째", "첫째", "방장")))
                .andExpect(jsonPath("$.data[*].role", contains("MEMBER", "MEMBER", "LEADER")))
                .andExpect(jsonPath("$.data[*].status", everyItem(is("ACTIVE"))))
                .andExpect(jsonPath("$.data[2].profileImageUrl").value("https://cdn.test/leader.png"))
                .andExpect(jsonPath("$.data[0].joinedAt").exists());
        assertThat(USER_SERVICE.requests()).hasSize(1);
    }

    @Test
    @DisplayName("나갔다 다시 참여한 멤버는 다시 참여한 시각의 자리에 나온다")
    void members_rejoined_included() throws Exception {
        long id = challengeWithThreeMembers();
        ChallengeMember member = members.findByChallengeIdAndUserId(id, FIRST).orElseThrow();
        member.leave(JOINED.plusDays(1));
        members.saveAndFlush(member);
        members(id, LEADER).andExpect(jsonPath("$.data[*].userId", contains((int) LEADER, (int) SECOND)));

        member = members.findByChallengeIdAndUserId(id, FIRST).orElseThrow();
        member.rejoin(JOINED.plusDays(5));
        members.saveAndFlush(member);

        members(id, LEADER).andExpect(jsonPath("$.data[*].userId", contains((int) LEADER, (int) SECOND, (int) FIRST)));
    }

    @Test
    @DisplayName("시작 전 · 진행 중 · 종료된 챌린지에서 모두 조회된다")
    void members_everyLifecycleStatus() throws Exception {
        long id = challengeWithThreeMembers();
        for (String status : new String[]{"WAITING", "ACTIVE", "ENDED"}) {
            jdbc.update("UPDATE challenges SET status = ? WHERE id = ?", status, id);
            members(id, FIRST).andExpect(status().isOk()).andExpect(jsonPath("$.data", hasSize(3)));
        }
    }

    @Test
    @DisplayName("활성 멤버가 아니면 403이고, 나간 사람도 볼 수 없다. 이름은 조회하지 않는다")
    void members_notActiveMember_forbidden() throws Exception {
        long id = challengeWithThreeMembers();
        ChallengeMember member = members.findByChallengeIdAndUserId(id, FIRST).orElseThrow();
        member.leave(JOINED.plusDays(1));
        members.saveAndFlush(member);

        for (long userId : new long[]{OUTSIDER, FIRST}) {
            members(id, userId).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("NOT_CHALLENGE_MEMBER"));
        }
        assertThat(USER_SERVICE.requests()).isEmpty();
    }

    @Test
    @DisplayName("없거나 하드 삭제된 챌린지는 404다")
    void members_missingOrDeletedChallenge_notFound() throws Exception {
        long id = challengeWithThreeMembers();
        jdbc.update("DELETE FROM challenge_members WHERE challenge_id = ?", id);
        jdbc.update("DELETE FROM challenges WHERE id = ?", id);

        members(id, LEADER).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("CHALLENGE_NOT_FOUND"));
    }

    // ── 장애 ──

    @Test
    @DisplayName("Redis와 user-service가 함께 멈춰도 랭킹은 3초 안에 200이고 이름만 빈다. 복구되면 이름이 돌아온다")
    void ranking_redisAndUserServiceHang_stillOkWithinGatewayLimit() throws Exception {
        long id = challengeWithThreeMembers();
        score(id, LEADER, 5);
        score(id, FIRST, 3);
        score(id, SECOND, 1);
        USER_SERVICE.mode(Mode.HANG);

        long startedAt = System.nanoTime();
        ranking(id, LEADER, 3).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rankings[*].userId", contains((int) LEADER, (int) FIRST, (int) SECOND)))
                .andExpect(jsonPath("$.data.rankings[*].acceptedCount", contains(5, 3, 1)))
                .andExpect(jsonPath("$.data.rankings[*].nickname", everyItem(nullValue())))
                .andExpect(jsonPath("$.data.rankings[*].withdrawn", everyItem(is(false))))
                .andExpect(jsonPath("$.data.totalMembers").value(3));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);
        assertThat(elapsed).isLessThan(GATEWAY_LIMIT);

        USER_SERVICE.mode(Mode.NORMAL);
        ranking(id, LEADER, 3).andExpect(jsonPath("$.data.rankings[*].nickname", contains("방장", "첫째", "둘째")));
    }

    @Test
    @DisplayName("Redis와 user-service가 함께 멈춘 채 랭킹 20건이 동시에 와도 모두 3초 안에 200이다")
    void ranking_concurrentRequestsWhileHanging_allWithinGatewayLimit() throws Exception {
        long id = challengeWithThreeMembers();
        USER_SERVICE.mode(Mode.HANG);
        int requests = 20;
        CountDownLatch start = new CountDownLatch(1);

        try (ExecutorService executor = Executors.newFixedThreadPool(requests)) {
            List<Future<Duration>> elapsed = IntStream.range(0, requests).mapToObj(i -> executor.submit(() -> {
                start.await();
                long startedAt = System.nanoTime();
                ranking(id, LEADER, 3).andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.totalMembers").value(3));
                return Duration.ofNanos(System.nanoTime() - startedAt);
            })).toList();
            start.countDown();

            for (Future<Duration> future : elapsed) {
                assertThat(future.get()).isLessThan(GATEWAY_LIMIT);
            }
        }
    }

    @Test
    @DisplayName("200ms에 포기한 랭킹 Redis 조회는 취소된다. 뒤에 남아 스레드를 쥐지 않는다")
    void rankingRedisRead_timedOut_isCancelled() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);

        String result = circuitBreakerFactory.create(RANKING_REDIS_CIRCUIT_BREAKER).run(() -> {
            try {
                Thread.sleep(GATEWAY_LIMIT);
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return "redis";
        }, cause -> "db");

        assertThat(result).isEqualTo("db");
        assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    @DisplayName("user-service가 멈춰도 멤버 목록은 3초 안에 200이고 userId · 역할은 그대로 나온다")
    void members_userServiceHang_stillOkWithinGatewayLimit() throws Exception {
        long id = challengeWithThreeMembers();
        USER_SERVICE.mode(Mode.HANG);

        long startedAt = System.nanoTime();
        members(id, LEADER).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].userId", contains((int) LEADER, (int) FIRST, (int) SECOND)))
                .andExpect(jsonPath("$.data[*].nickname", everyItem(nullValue())))
                .andExpect(jsonPath("$.data[*].withdrawn", everyItem(is(false))));
        assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(GATEWAY_LIMIT);
    }

    @Test
    @DisplayName("연속 5회 실패하면 서킷이 열려 호출 없이 200을 주고, 닫히면 이름이 돌아온다")
    void members_circuitOpen_skipsCallAndRecovers() throws Exception {
        long id = challengeWithThreeMembers();
        USER_SERVICE.mode(Mode.UNAVAILABLE);
        for (int i = 0; i < 5; i++) {
            members(id, LEADER).andExpect(status().isOk());
        }
        CircuitBreaker breaker = circuitBreakers.circuitBreaker(CIRCUIT_BREAKER);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int callsBefore = USER_SERVICE.requests().size();

        members(id, LEADER).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].nickname", everyItem(nullValue())));
        assertThat(USER_SERVICE.requests()).hasSize(callsBefore);
        assertThat(circuitBreakers.circuitBreaker("routine-service-cb").getState()).isEqualTo(CircuitBreaker.State.CLOSED);

        USER_SERVICE.mode(Mode.NORMAL);
        breaker.reset();
        members(id, LEADER).andExpect(jsonPath("$.data[*].nickname", containsInAnyOrder("방장", "첫째", "둘째")));
    }

    // ── 트랜잭션 경계 ──

    @Test
    @DisplayName("이름을 조회하는 시점에는 트랜잭션이 없다")
    void names_fetchedOutsideTransaction() throws Exception {
        long id = challengeWithThreeMembers();
        AtomicReference<Boolean> inTransaction = new AtomicReference<>();
        doAnswer(invocation -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            return invocation.callRealMethod();
        }).when(userServiceGrpcClient).getProfiles(any());

        ranking(id, LEADER, 3).andExpect(status().isOk());
        assertThat(inTransaction.getAndSet(null)).isFalse();
        members(id, LEADER).andExpect(status().isOk());
        assertThat(inTransaction.get()).isFalse();
    }

    @Test
    @DisplayName("트랜잭션 안에서 부르면 거부한다")
    void insideTransaction_rejected() {
        long id = challengeWithThreeMembers();

        assertThatThrownBy(() -> new TransactionTemplate(transactionManager)
                .execute(status -> profileQueryService.getMembers(id, LEADER)))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    // ── 헬퍼 ──

    private ResultActions ranking(long challengeId, long userId, int limit) throws Exception {
        return mvc.perform(get("/api/v1/challenges/{id}/ranking", challengeId)
                .param("limit", String.valueOf(limit)).header("X-User-Id", userId));
    }

    private ResultActions members(long challengeId, long userId) throws Exception {
        return mvc.perform(get("/api/v1/challenges/{id}/members", challengeId).header("X-User-Id", userId));
    }

    private long challengeWithThreeMembers() {
        Challenge challenge = saveChallenge();
        members.saveAndFlush(ChallengeMember.createLeader(challenge, LEADER, JOINED));
        members.saveAndFlush(ChallengeMember.createMember(challenge, FIRST, JOINED.plusHours(1)));
        members.saveAndFlush(ChallengeMember.createMember(challenge, SECOND, JOINED.plusHours(2)));
        return challenge.getId();
    }

    private Challenge saveChallenge() {
        LocalDate startedAt = LocalDate.of(2026, 6, 10);
        return challenges.saveAndFlush(Challenge.builder()
                .routineDefinition(ChallengeRoutineDefinition.of("루틴", ScheduleType.DAILY, null, null))
                .creatorUserId(LEADER).title("걷기").maxMembers(10).categoryCode("HEALTH")
                .startedAt(startedAt).endedAt(startedAt.plusDays(29)).build());
    }

    private void score(long challengeId, long userId, int acceptedCount) {
        ChallengeMemberSummary summary = ChallengeMemberSummary.create(challengeId, userId);
        summary.applyAcceptedCount(acceptedCount, 1, JOINED);
        summaries.saveAndFlush(summary);
    }

    /** 연결은 커널이 받아 주지만 아무도 읽지 않아 답이 오지 않는다. */
    private static ServerSocket openSilentSocket() {
        try {
            return new ServerSocket(0, 200, InetAddress.getByName("127.0.0.1"));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
