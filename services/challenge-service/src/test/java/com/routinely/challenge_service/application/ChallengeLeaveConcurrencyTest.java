package com.routinely.challenge_service.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.challenge_service.domain.challenge.Challenge;
import com.routinely.challenge_service.domain.challenge.ChallengeImage;
import com.routinely.challenge_service.domain.challenge.ChallengeQueryRepository;
import com.routinely.challenge_service.domain.challenge.ChallengeRepository;
import com.routinely.challenge_service.domain.challenge.ChallengeRoutineDefinition;
import com.routinely.challenge_service.domain.inbox.ChallengeInbox;
import com.routinely.challenge_service.domain.inbox.ChallengeInboxRepository;
import com.routinely.challenge_service.domain.inbox.InboxStatus;
import com.routinely.challenge_service.domain.member.ChallengeMember;
import com.routinely.challenge_service.domain.member.ChallengeMemberRepository;
import com.routinely.challenge_service.domain.member.ChallengeMemberRole;
import com.routinely.challenge_service.domain.summary.ChallengeMemberSummary;
import com.routinely.challenge_service.domain.summary.ChallengeMemberSummaryRepository;
import com.routinely.challenge_service.infrastructure.kafka.KafkaTopic;
import com.routinely.challenge_service.infrastructure.redis.ChallengeRankingRedisRepository;
import com.routinely.challenge_service.infrastructure.scheduler.ChallengeStatusTransitionScheduler;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.schedule.ScheduleType;
import com.routinely.jpa.config.JpaAuditingConfig;
import com.routinely.storage.FileStorage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

/**
 * 하드 삭제(#159)가 같은 챌린지를 건드리는 다른 트랜잭션과 겹칠 때의 동작을 실제 PostgreSQL로 고정한다.
 *
 * <p>Mock으로는 행 락과 FK를 검증할 수 없다. 한 트랜잭션이 락을 잡은 채로 다른 스레드를 돌리고,
 * 그 스레드가 <b>이 트랜잭션 때문에 실제로 락을 기다리는 것</b>을 {@code pg_blocking_pids()}로 확인한 뒤 커밋한다.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({JpaAuditingConfig.class, ChallengeService.class, ChallengeLeaveService.class, ChallengeImageService.class,
        ChallengeImageWriter.class, ChallengeRankingInboxProcessor.class, ChallengeStatusTransitionScheduler.class,
        ChallengeLeaveConcurrencyTest.Config.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:tc:postgresql:17-alpine:///challenge_leave_db",
        "spring.datasource.driver-class-name=org.testcontainers.jdbc.ContainerDatabaseDriver",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect"
})
@DisplayName("챌린지 하드 삭제 동시성 (#159)")
class ChallengeLeaveConcurrencyTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 6, 8);
    private static final long LEADER_ID = 1L;
    private static final long PAST_MEMBER_ID = 2L;
    private static final long JOINER_ID = 3L;
    private static final String OLD_KEY = "challenge-images/2026/06/old.jpg";
    private static final String NEW_KEY = "challenge-images/2026/06/new.jpg";
    private static final AtomicInteger MESSAGE_SEQ = new AtomicInteger();

    @TestConfiguration
    static class Config {
        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-06-07T15:00:00Z"), ZoneId.of("Asia/Seoul"));
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    @MockitoBean ChallengeQueryRepository challengeQueryRepository;
    @MockitoBean FileStorage fileStorage;
    @MockitoBean ChallengeRankingRedisRepository rankingRedisRepository;

    @Autowired ChallengeRepository challenges;
    @Autowired ChallengeMemberRepository members;
    @Autowired ChallengeMemberSummaryRepository summaries;
    @Autowired ChallengeInboxRepository inboxes;
    @Autowired ChallengeService challengeService;
    @Autowired ChallengeLeaveService leaveService;
    @Autowired ChallengeImageWriter imageWriter;
    @Autowired ChallengeRankingInboxProcessor processor;
    @Autowired ChallengeStatusTransitionScheduler scheduler;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired DataSource dataSource;

    // ── 하드 삭제 자체 ──

    @Test
    @DisplayName("과거 LEFT 멤버와 summary까지 챌린지 ID 기준으로 전부 지우고, left를 적재하지 않는다")
    void hardDelete_removesEveryRowOfChallenge() {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY.plusDays(3));
        savePastMember(challengeId, PAST_MEMBER_ID);
        summaries.saveAndFlush(ChallengeMemberSummary.create(challengeId, LEADER_ID));
        summaries.saveAndFlush(ChallengeMemberSummary.create(challengeId, PAST_MEMBER_ID));
        long outboxBefore = count("SELECT count(*) FROM challenge_outbox WHERE aggregate_id = ?", challengeId);

        leaveService.leave(challengeId, LEADER_ID, null);

        assertChallengeGone(challengeId);
        assertThat(count("SELECT count(*) FROM challenge_outbox WHERE aggregate_id = ?", challengeId))
                .isEqualTo(outboxBefore);
        verify(rankingRedisRepository).deleteRanking(challengeId);
    }

    @Test
    @DisplayName("참여 시각이 같으면 id가 작은 멤버가 자동 승계한다")
    void autoSuccession_sameJoinedAt_lowerIdWins() {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY.plusDays(3));
        Challenge challenge = challenges.findById(challengeId).orElseThrow();
        LocalDateTime sameTime = TODAY.atStartOfDay();
        // 사용자 ID와 행 id의 순서를 일부러 엇갈리게 넣는다 — 300이 먼저 저장돼 id가 작다
        members.saveAndFlush(ChallengeMember.createMember(challenge, 300L, sameTime));
        members.saveAndFlush(ChallengeMember.createMember(challenge, 200L, sameTime));

        leaveService.leave(challengeId, LEADER_ID, null);

        assertThat(members.findByChallengeIdAndUserId(challengeId, 300L).orElseThrow().getRole())
                .isEqualTo(ChallengeMemberRole.LEADER);
        assertThat(members.findByChallengeIdAndUserId(challengeId, 200L).orElseThrow().getRole())
                .isEqualTo(ChallengeMemberRole.MEMBER);
    }

    // ── 랭킹 처리기와의 경합 ──

    @Test
    @DisplayName("처리기가 멤버 락을 먼저 잡고 summary를 넣어도, 삭제는 기다렸다가 그 summary까지 지우고 성공한다")
    void processorHoldsMemberLockFirst_deleteWaitsAndSucceeds() throws Exception {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY.plusDays(3));
        savePastMember(challengeId, PAST_MEMBER_ID);
        Long inboxId = saveJoinedInbox(challengeId, PAST_MEMBER_ID);

        CompletableFuture<Void> leave = inTransaction(() -> {
            processor.processInbox(inboxId); // 멤버(2) 행을 잠그고 summary를 INSERT한 채 커밋을 미룬다
            return runAndAwaitLockWait(() -> leaveService.leave(challengeId, LEADER_ID, null));
        });
        leave.get(10, TimeUnit.SECONDS);

        assertChallengeGone(challengeId);
        assertThat(inboxes.findById(inboxId).orElseThrow().getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("삭제가 먼저 멤버 락을 잡으면, 처리기는 기다린 뒤 챌린지가 없음을 보고 PROCESSED로 끝낸다")
    void deleteHoldsLockFirst_processorSkipsAsProcessed() throws Exception {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY.plusDays(3));
        Long inboxId = saveJoinedInbox(challengeId, LEADER_ID);

        CompletableFuture<Void> process = inTransaction(() -> {
            challengeService.leaveChallenge(challengeId, LEADER_ID, null);
            return runAndAwaitLockWait(() -> processor.processInbox(inboxId));
        });
        process.get(10, TimeUnit.SECONDS);

        assertChallengeGone(challengeId);
        assertThat(inboxes.findById(inboxId).orElseThrow().getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    // ── 참여 · 시작 전이 · 이미지 변경과의 직렬화 ──

    @Test
    @DisplayName("참여가 커밋되기 전에 방장이 나가면 기다렸다가 둘이 된 것을 보고 삭제 대신 승계한다")
    void joinUncommitted_thenLeave_succeedsInsteadOfDelete() throws Exception {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY.plusDays(3));

        CompletableFuture<Void> leave = inTransaction(() -> {
            challengeService.joinChallenge(challengeId, JOINER_ID);
            return runAndAwaitLockWait(() -> leaveService.leave(challengeId, LEADER_ID, null));
        });
        leave.get(10, TimeUnit.SECONDS);

        assertThat(challenges.findById(challengeId)).isPresent();
        assertThat(members.findByChallengeIdAndUserId(challengeId, JOINER_ID).orElseThrow().getRole())
                .isEqualTo(ChallengeMemberRole.LEADER);
    }

    @Test
    @DisplayName("하드 삭제가 커밋되기 전에 참여하면 기다렸다가 CHALLENGE_NOT_FOUND가 된다")
    void leaveUncommitted_thenJoin_notFound() {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY.plusDays(3));

        CompletableFuture<Void> join = inTransaction(() -> {
            challengeService.leaveChallenge(challengeId, LEADER_ID, null);
            return runAndAwaitLockWait(() -> challengeService.joinChallenge(challengeId, JOINER_ID));
        });

        assertThatThrownBy(() -> join.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .cause().isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CHALLENGE_NOT_FOUND));
        assertChallengeGone(challengeId);
    }

    @Test
    @DisplayName("하드 삭제가 커밋되기 전에 시작 전이가 돌면 기다렸다가 사라진 챌린지를 시작하지 않는다")
    void leaveUncommitted_thenStartTransition_skips() throws Exception {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY);

        CompletableFuture<Void> transition = inTransaction(() -> {
            challengeService.leaveChallenge(challengeId, LEADER_ID, null);
            return runAndAwaitLockWait(scheduler::transitionChallengeStatus);
        });
        transition.get(10, TimeUnit.SECONDS);

        assertChallengeGone(challengeId);
        assertThat(count("SELECT count(*) FROM challenge_outbox WHERE aggregate_id = ? AND event_type = ?",
                challengeId, KafkaTopic.CHALLENGE_STARTED)).isZero();
    }

    @Test
    @DisplayName("이미지 교체가 커밋되기 전에 하드 삭제하면 기다렸다가, 커밋 뒤에 교체된 새 이미지를 지운다")
    void imageChangeUncommitted_thenHardDelete_deletesNewImageAfterCommit() throws Exception {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY.plusDays(3));
        // S3 삭제 시점에 다른 커넥션에서 챌린지가 이미 안 보여야 한다 — 커밋 뒤에 지운다는 뜻이다
        AtomicInteger rowsSeenAtS3Delete = new AtomicInteger(-1);
        doAnswer(invocation -> {
            rowsSeenAtS3Delete.set((int) count("SELECT count(*) FROM challenges WHERE id = ?", challengeId));
            return null;
        }).when(fileStorage).delete(NEW_KEY);

        CompletableFuture<Void> leave = inTransaction(() -> {
            imageWriter.changeImage(challengeId, LEADER_ID, ChallengeImage.of("new-url", NEW_KEY));
            return runAndAwaitLockWait(() -> leaveService.leave(challengeId, LEADER_ID, null));
        });
        leave.get(10, TimeUnit.SECONDS);

        assertChallengeGone(challengeId);
        verify(fileStorage).delete(NEW_KEY);
        assertThat(rowsSeenAtS3Delete.get()).isZero();
    }

    @Test
    @DisplayName("지목 검증이 실패하면 롤백되어 챌린지 · 이미지가 그대로이고 S3를 건드리지 않는다")
    void designationRejected_rollsBackAndKeepsImage() {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY.plusDays(3));
        imageWriter.changeImage(challengeId, LEADER_ID, ChallengeImage.of("old-url", OLD_KEY));

        assertThatThrownBy(() -> leaveService.leave(challengeId, LEADER_ID, PAST_MEMBER_ID))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED));

        assertThat(challenges.findById(challengeId).orElseThrow().getImageObjectKey()).isEqualTo(OLD_KEY);
        assertThat(members.findByChallengeIdAndUserId(challengeId, LEADER_ID).orElseThrow().isActive()).isTrue();
        org.mockito.Mockito.verifyNoInteractions(fileStorage, rankingRedisRepository);
    }

    @Test
    @DisplayName("바깥 트랜잭션 안에서 탈퇴를 부르면 시작 전에 거절한다 — 커밋 전에 S3 · Redis를 지우지 않는다")
    void leaveInsideOuterTransaction_rejectedBeforeAnyChange() {
        Long challengeId = saveWaitingChallengeWithLeader(TODAY.plusDays(3));
        imageWriter.changeImage(challengeId, LEADER_ID, ChallengeImage.of("old-url", OLD_KEY));

        assertThatThrownBy(() -> inTransaction(() -> {
            leaveService.leave(challengeId, LEADER_ID, null);
            return null;
        })).isInstanceOf(IllegalTransactionStateException.class);

        assertThat(challenges.findById(challengeId)).isPresent();
        assertThat(members.findByChallengeIdAndUserId(challengeId, LEADER_ID).orElseThrow().isActive()).isTrue();
        org.mockito.Mockito.verifyNoInteractions(fileStorage, rankingRedisRepository);
    }

    // ── 헬퍼 ──

    private Long saveWaitingChallengeWithLeader(LocalDate startedAt) {
        Challenge challenge = Challenge.builder()
                .routineDefinition(ChallengeRoutineDefinition.of("루틴", ScheduleType.DAILY, null, null))
                .creatorUserId(LEADER_ID).title("걷기").maxMembers(10).categoryCode("HEALTH")
                .startedAt(startedAt).endedAt(startedAt.plusDays(29)).build();
        challenges.saveAndFlush(challenge);
        members.saveAndFlush(ChallengeMember.createLeader(challenge, LEADER_ID, TODAY.minusDays(2).atStartOfDay()));
        return challenge.getId();
    }

    private void savePastMember(Long challengeId, long userId) {
        Challenge challenge = challenges.findById(challengeId).orElseThrow();
        ChallengeMember member = ChallengeMember.createMember(challenge, userId, TODAY.minusDays(1).atStartOfDay());
        member.leave(TODAY.minusDays(1).atTime(12, 0));
        members.saveAndFlush(member);
    }

    private Long saveJoinedInbox(Long challengeId, long userId) {
        String payload = """
                {"eventId":"e","occurredAt":"2026-06-07T00:00:00Z","challengeId":%d,"challengeName":"걷기",\
                "userId":%d,"role":"MEMBER"}""".formatted(challengeId, userId);
        ChallengeInbox inbox = ChallengeInbox.received("leave-race-" + MESSAGE_SEQ.incrementAndGet(),
                KafkaTopic.CHALLENGE_MEMBER_JOINED, payload, "CHALLENGE", challengeId, TODAY.atStartOfDay());
        return inboxes.saveAndFlush(inbox).getId();
    }

    private void assertChallengeGone(Long challengeId) {
        assertThat(count("SELECT count(*) FROM challenges WHERE id = ?", challengeId)).isZero();
        assertThat(count("SELECT count(*) FROM challenge_members WHERE challenge_id = ?", challengeId)).isZero();
        assertThat(count("SELECT count(*) FROM challenge_member_summary WHERE challenge_id = ?", challengeId)).isZero();
    }

    private long count(String sql, Object... args) {
        Long result = new JdbcTemplate(dataSource).queryForObject(sql, Long.class, args);
        return result == null ? 0 : result;
    }

    private <T> T inTransaction(java.util.function.Supplier<T> body) {
        return new TransactionTemplate(transactionManager).execute(status -> body.get());
    }

    /**
     * 다른 스레드에서 돌리고, 그 작업이 <b>지금 이 트랜잭션 때문에</b> 락을 기다리기 시작할 때까지 막는다.
     *
     * <p>반드시 {@link #inTransaction} 안에서 부른다. 이 스레드의 JDBC 호출은 진행 중인 트랜잭션의 커넥션을 쓰므로
     * {@code pg_backend_pid()}가 선행 트랜잭션의 세션이다. {@code pg_blocking_pids()}로 그 세션에 막힌 세션이
     * 생겼는지 본다 — DB 전체의 락 대기 수를 세면 무관한 세션의 대기로 너무 일찍 커밋할 수 있다.
     */
    private CompletableFuture<Void> runAndAwaitLockWait(Runnable task) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        Integer blockerPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
        CompletableFuture<Void> running = CompletableFuture.runAsync(task);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))",
                    Integer.class, blockerPid);
            if (waiting != null && waiting > 0) {
                return running;
            }
            if (running.isDone()) {
                fail("다른 트랜잭션이 락을 기다리지 않고 끝났다");
            }
            sleepBriefly();
        }
        fail("10초 안에 다른 트랜잭션이 락을 기다리지 않았다");
        return running;
    }

    private void sleepBriefly() {
        try {
            Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
