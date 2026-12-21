package com.routinely.challenge_service.application;

import com.routinely.challenge_service.domain.challenge.ChallengeRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.challenge_service.domain.inbox.ChallengeInbox;
import com.routinely.challenge_service.domain.inbox.ChallengeInboxRepository;
import com.routinely.challenge_service.domain.inbox.InboxStatus;
import com.routinely.challenge_service.domain.summary.ChallengeMemberSummary;
import com.routinely.challenge_service.domain.summary.ChallengeMemberSummaryRepository;
import com.routinely.challenge_service.infrastructure.kafka.KafkaTopic;
import com.routinely.challenge_service.infrastructure.redis.ChallengeRankingRedisRepository;
import com.routinely.core.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("ChallengeRankingInboxProcessor")
class ChallengeRankingInboxProcessorTest {

    private static final long CHALLENGE_ID = 7L;
    private static final long USER_ID = 42L;

    private ChallengeInboxRepository inboxRepository;
    private ChallengeMemberSummaryRepository summaryRepository;
    private ChallengeRankingRedisRepository rankingRedisRepository;
    private ChallengeRankingInboxProcessor processor;
    private ChallengeRepository challengeRepository;
    private com.routinely.challenge_service.domain.member.ChallengeMemberRepository memberRepository;
    private com.routinely.challenge_service.domain.member.ChallengeMember member;

    @BeforeEach
    void setUp() {
        inboxRepository = mock(ChallengeInboxRepository.class);
        summaryRepository = mock(ChallengeMemberSummaryRepository.class);
        rankingRedisRepository = mock(ChallengeRankingRedisRepository.class);
        Clock clock = Clock.fixed(Instant.parse("2026-06-30T00:00:00Z"), ZoneOffset.UTC);
        memberRepository = mock(com.routinely.challenge_service.domain.member.ChallengeMemberRepository.class);
        member = mock(com.routinely.challenge_service.domain.member.ChallengeMember.class);
        when(member.getStatus()).thenReturn(com.routinely.challenge_service.domain.member.MembershipStatus.ACTIVE);
        when(memberRepository.findLockedByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.of(member));
        challengeRepository = mock(ChallengeRepository.class);
        when(challengeRepository.existsById(CHALLENGE_ID)).thenReturn(true);
        processor = new ChallengeRankingInboxProcessor(inboxRepository, summaryRepository, rankingRedisRepository,
                memberRepository, challengeRepository, new ObjectMapper(), clock);
    }

    @Test
    @DisplayName("member.joined 처리 시 집계 행이 없으면 0% 행을 생성하고 ZSET 점수를 0으로 등록한다")
    void processMemberJoined_whenSummaryAbsent_createsZeroSummaryAndZsetEntry() {
        String payload = """
                {"eventId":"evt-1","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,
                 "challengeName":"5km 러닝","userId":42,"role":"MEMBER"}""";
        ChallengeInbox inbox = receivedInbox(KafkaTopic.CHALLENGE_MEMBER_JOINED, payload);
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.empty());

        processor.processInbox(1L);

        ArgumentCaptor<ChallengeMemberSummary> captor = ArgumentCaptor.forClass(ChallengeMemberSummary.class);
        verify(summaryRepository).save(captor.capture());
        assertThat(captor.getValue().getChallengeId()).isEqualTo(CHALLENGE_ID);
        assertThat(captor.getValue().getUserId()).isEqualTo(USER_ID);
        assertThat(captor.getValue().getAcceptedCount()).isZero();
        verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 0.0);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("방장(LEADER)의 member.joined도 0회 집계 행과 ZSET 0점을 만든다 — 첫 인증 전에도 랭킹에 보인다")
    void processMemberJoined_leader_seedsZeroSummaryAndZsetEntry() {
        String payload = """
                {"eventId":"evt-leader","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,
                 "challengeName":"5km 러닝","userId":42,"role":"LEADER"}""";
        ChallengeInbox inbox = receivedInbox(KafkaTopic.CHALLENGE_MEMBER_JOINED, payload);
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.empty());

        processor.processInbox(1L);

        ArgumentCaptor<ChallengeMemberSummary> captor = ArgumentCaptor.forClass(ChallengeMemberSummary.class);
        verify(summaryRepository).save(captor.capture());
        assertThat(captor.getValue().getAcceptedCount()).isZero();
        assertThat(captor.getValue().getLastCompletedAt()).isNull();
        // 방장 행은 생성 트랜잭션에서 먼저 커밋되므로 잠금 조회가 성공한다
        verify(memberRepository).findLockedByChallengeIdAndUserId(CHALLENGE_ID, USER_ID);
        verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 0.0);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("member.joined 처리 시 집계 행이 이미 있으면 0으로 되돌리지 않고 기존 점수로 ZSET에 넣는다 — 재참여 복원")
    void processMemberJoined_whenSummaryExists_restoresExistingScore() {
        ChallengeInbox inbox = receivedInbox(KafkaTopic.CHALLENGE_MEMBER_JOINED, joinedPayload("evt-1"));
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
        var summary = ChallengeMemberSummary.create(CHALLENGE_ID, USER_ID);
        summary.applyAcceptedCount(5, 3, LocalDateTime.of(2026, 6, 29, 0, 0));
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.of(summary));

        processor.processInbox(1L);

        verify(summaryRepository, never()).save(org.mockito.ArgumentMatchers.any());
        verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 5.0);
        assertThat(summary.getAcceptedCount()).isEqualTo(5);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("이미 탈퇴한 멤버의 늦은 member.joined는 집계 행이 있어도 ZSET에 넣지 않는다")
    void processMemberJoined_whenMemberAlreadyLeft_doesNotRestore() {
        when(member.getStatus()).thenReturn(com.routinely.challenge_service.domain.member.MembershipStatus.LEFT);
        ChallengeInbox inbox = receivedInbox(KafkaTopic.CHALLENGE_MEMBER_JOINED, joinedPayload("evt-1"));
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID))
                .thenReturn(Optional.of(ChallengeMemberSummary.create(CHALLENGE_ID, USER_ID)));

        processor.processInbox(1L);

        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("member.left 처리 시 탈퇴한 멤버를 ZSET에서 빼고 summary 행은 지우지 않는다")
    void processMemberLeft_whenMemberLeft_removesFromZsetAndKeepsSummary() {
        when(member.getStatus()).thenReturn(com.routinely.challenge_service.domain.member.MembershipStatus.LEFT);
        ChallengeInbox inbox = receivedInbox(KafkaTopic.CHALLENGE_MEMBER_LEFT, leftPayload("evt-left", "ACTIVE"));
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        processor.processInbox(1L);

        verify(memberRepository).findLockedByChallengeIdAndUserId(CHALLENGE_ID, USER_ID);
        verify(rankingRedisRepository).remove(CHALLENGE_ID, USER_ID);
        verify(summaryRepository, never()).delete(org.mockito.ArgumentMatchers.any());
        verify(summaryRepository, never()).save(org.mockito.ArgumentMatchers.any());
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("member.left가 재참여보다 늦게 처리돼도 멤버가 지금 ACTIVE면 ZSET에서 빼지 않는다")
    void processMemberLeft_whenProcessedAfterRejoin_keepsZsetEntry() {
        // 재참여가 이미 커밋돼 멤버 행은 ACTIVE다(setUp 기본값).
        ChallengeInbox inbox = receivedInbox(KafkaTopic.CHALLENGE_MEMBER_LEFT, leftPayload("evt-left", "WAITING"));
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        processor.processInbox(1L);

        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("member.left의 멤버 행이 없는데 챌린지는 있으면 예외를 던져 재시도 대상으로 남긴다")
    void processMemberLeft_whenMemberMissing_throws() {
        when(memberRepository.findLockedByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.empty());
        ChallengeInbox inbox = receivedInbox(KafkaTopic.CHALLENGE_MEMBER_LEFT, leftPayload("evt-left", "ACTIVE"));
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        assertThatThrownBy(() -> processor.processInbox(1L)).isInstanceOf(BusinessException.class);
        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.RECEIVED);
    }

    // ── #159 삭제된 챌린지의 늦은 이벤트 · left 페이로드 호환 ──

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {KafkaTopic.CHALLENGE_MEMBER_JOINED, KafkaTopic.CHALLENGE_MEMBER_LEFT,
            KafkaTopic.ROUTINE_EXECUTION_COMPLETED, KafkaTopic.ROUTINE_EXECUTION_CANCELLED})
    @DisplayName("멤버도 챌린지도 없으면(하드 삭제됨) 할 일 없이 PROCESSED로 끝낸다")
    void process_whenChallengeHardDeleted_marksProcessedWithoutSideEffects(String eventType) {
        when(memberRepository.findLockedByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.empty());
        when(challengeRepository.existsById(CHALLENGE_ID)).thenReturn(false);
        ChallengeInbox inbox = receivedInbox(eventType, payloadOf(eventType));
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        processor.processInbox(1L);

        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
        verify(summaryRepository, never()).save(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {KafkaTopic.CHALLENGE_MEMBER_JOINED, KafkaTopic.ROUTINE_EXECUTION_COMPLETED,
            KafkaTopic.ROUTINE_EXECUTION_CANCELLED})
    @DisplayName("챌린지는 있는데 멤버만 없으면 지금처럼 예외를 던져 재시도 대상으로 남긴다")
    void process_whenOnlyMemberMissing_throws(String eventType) {
        when(memberRepository.findLockedByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.empty());
        ChallengeInbox inbox = receivedInbox(eventType, payloadOf(eventType));
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        assertThatThrownBy(() -> processor.processInbox(1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("랭킹 멤버를 찾을 수 없습니다.");
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.RECEIVED);
        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            // #159 이전 — 두 키가 없다
            """
            {"eventId":"e","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,"reason":"LEFT","challengeStatus":"ACTIVE"}""",
            // 승계 없음 — null
            """
            {"eventId":"e","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,"reason":"LEFT","challengeStatus":"ACTIVE","newLeaderUserId":null,"challengeName":"5km 러닝"}""",
            // 승계 있음 — 값
            """
            {"eventId":"e","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,"reason":"LEFT","challengeStatus":"ACTIVE","newLeaderUserId":43,"challengeName":"5km 러닝"}"""
    })
    @DisplayName("member.left는 옛 형식 · null · 값이 든 형식 모두 같은 규칙으로 ZSET에서 뺀다")
    void processMemberLeft_acceptsOldNullAndValuedPayloads(String payload) {
        when(member.getStatus()).thenReturn(com.routinely.challenge_service.domain.member.MembershipStatus.LEFT);
        ChallengeInbox inbox = receivedInbox(KafkaTopic.CHALLENGE_MEMBER_LEFT, payload);
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        processor.processInbox(1L);

        verify(rankingRedisRepository).remove(CHALLENGE_ID, USER_ID);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    private static String payloadOf(String eventType) {
        return switch (eventType) {
            case KafkaTopic.CHALLENGE_MEMBER_JOINED -> joinedPayload("evt-late");
            case KafkaTopic.CHALLENGE_MEMBER_LEFT -> leftPayload("evt-late", "WAITING");
            default -> """
                    {"eventId":"evt-late","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,
                     "acceptedCount":1,"reachedAt":"2026-06-29T00:00:00Z","revision":1}""";
        };
    }

    @Test
    @DisplayName("참여 → 완료 → 탈퇴 → 재참여 순서로 처리하면 ZSET 점수가 탈퇴 전 값으로 돌아온다")
    void joinCompleteLeaveRejoin_restoresScore() {
        var saved = new java.util.concurrent.atomic.AtomicReference<ChallengeMemberSummary>();
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID))
                .thenAnswer(invocation -> Optional.ofNullable(saved.get()));
        when(summaryRepository.save(org.mockito.ArgumentMatchers.any(ChallengeMemberSummary.class)))
                .thenAnswer(invocation -> {
                    saved.set(invocation.getArgument(0));
                    return invocation.getArgument(0);
                });
        var active = com.routinely.challenge_service.domain.member.MembershipStatus.ACTIVE;
        var left = com.routinely.challenge_service.domain.member.MembershipStatus.LEFT;

        process(KafkaTopic.CHALLENGE_MEMBER_JOINED, joinedPayload("evt-join"), active);
        process(KafkaTopic.ROUTINE_EXECUTION_COMPLETED, """
                {"eventId":"evt-done","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,
                 "acceptedCount":3,"reachedAt":"2026-06-29T00:00:00Z","revision":3}""", active);
        process(KafkaTopic.CHALLENGE_MEMBER_LEFT, leftPayload("evt-left", "WAITING"), left);
        process(KafkaTopic.CHALLENGE_MEMBER_JOINED, joinedPayload("evt-rejoin"), active);

        var inOrder = org.mockito.Mockito.inOrder(rankingRedisRepository);
        inOrder.verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 0.0);
        inOrder.verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 3.0);
        inOrder.verify(rankingRedisRepository).remove(CHALLENGE_ID, USER_ID);
        inOrder.verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 3.0);
        assertThat(saved.get().getAcceptedCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("첫 member.joined가 탈퇴 뒤에 처리되면 summary만 만들고, 이어진 탈퇴 · 재참여 처리 뒤 ZSET은 0점으로 수렴한다")
    void lateFirstJoined_afterLeave_thenRejoin_convergesToZero() {
        var saved = summaryKeptInMemory();
        var active = com.routinely.challenge_service.domain.member.MembershipStatus.ACTIVE;
        var left = com.routinely.challenge_service.domain.member.MembershipStatus.LEFT;

        // 참여 → 탈퇴가 커밋된 뒤에야 첫 joined가 처리된다 — summary가 아직 없다
        process(KafkaTopic.CHALLENGE_MEMBER_JOINED, joinedPayload("evt-join"), left);
        assertThat(saved.get()).isNotNull();
        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);

        process(KafkaTopic.CHALLENGE_MEMBER_LEFT, leftPayload("evt-left", "WAITING"), left);
        process(KafkaTopic.CHALLENGE_MEMBER_JOINED, joinedPayload("evt-rejoin"), active);

        var inOrder = org.mockito.Mockito.inOrder(rankingRedisRepository);
        inOrder.verify(rankingRedisRepository).remove(CHALLENGE_ID, USER_ID);
        inOrder.verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 0.0);
        inOrder.verifyNoMoreInteractions();
        verify(summaryRepository, org.mockito.Mockito.times(1))
                .save(org.mockito.ArgumentMatchers.any(ChallengeMemberSummary.class));
    }

    @Test
    @DisplayName("재참여가 커밋된 뒤 완료 이벤트가 두 member.joined와 탈퇴보다 먼저 처리돼도 ZSET은 완료 점수로 수렴한다")
    void completedFirst_afterRejoinCommitted_thenBothJoinedAndLeft_convergesToCompletedScore() {
        var saved = summaryKeptInMemory();
        var active = com.routinely.challenge_service.domain.member.MembershipStatus.ACTIVE;

        // 참여 → 탈퇴 → 재참여가 모두 커밋된 상태(ACTIVE)에서 이벤트가 뒤섞여 처리된다
        process(KafkaTopic.ROUTINE_EXECUTION_COMPLETED, """
                {"eventId":"evt-done","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,
                 "acceptedCount":3,"reachedAt":"2026-06-29T00:00:00Z","revision":3}""", active);
        process(KafkaTopic.CHALLENGE_MEMBER_JOINED, joinedPayload("evt-join"), active);
        process(KafkaTopic.CHALLENGE_MEMBER_LEFT, leftPayload("evt-left", "WAITING"), active);
        process(KafkaTopic.CHALLENGE_MEMBER_JOINED, joinedPayload("evt-rejoin"), active);

        verify(rankingRedisRepository, never()).remove(CHALLENGE_ID, USER_ID);
        verify(rankingRedisRepository, never()).updateScore(CHALLENGE_ID, USER_ID, 0.0);
        verify(rankingRedisRepository, org.mockito.Mockito.times(3)).updateScore(CHALLENGE_ID, USER_ID, 3.0);
        assertThat(saved.get().getAcceptedCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("처리 대상이 아닌 eventType은 PROCESSED로 넘기지 않고 예외를 던져 실패로 남긴다")
    void processInbox_unknownEventType_throws() {
        ChallengeInbox inbox = receivedInbox("challenge.unknown", "{}");
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        assertThatThrownBy(() -> processor.processInbox(1L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("challenge.unknown");
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.RECEIVED);
    }

    @Test
    @DisplayName("탈퇴 멤버의 늦은 완료 이벤트는 집계만 갱신하고 ZSET에 다시 넣지 않는다")
    void processExecutionCompleted_leftMember_updatesOnlySummary() {
        when(member.getStatus()).thenReturn(com.routinely.challenge_service.domain.member.MembershipStatus.LEFT);
        ChallengeInbox inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_COMPLETED, """
                {"eventId":"evt-late","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,
                 "acceptedCount":4,"reachedAt":"2026-06-29T00:00:00Z","revision":4}""");
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.empty());

        processor.processInbox(1L);

        var captor = ArgumentCaptor.forClass(ChallengeMemberSummary.class);
        verify(summaryRepository).save(captor.capture());
        assertThat(captor.getValue().getAcceptedCount()).isEqualTo(4);
        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("routine.execution.completed 처리 시 payload 집계값으로 summary를 갱신하고 ZSET에 달성률을 반영한다")
    void processExecutionCompleted_upsertsSummaryAndUpdatesZsetWithRate() {
        String payload = """
                {"eventId":"evt-2","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,
                 "acceptedCount":10,"reachedAt":"2026-06-29T00:00:00Z","revision":12}""";
        ChallengeInbox inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_COMPLETED, payload);
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.empty());

        processor.processInbox(1L);

        ArgumentCaptor<ChallengeMemberSummary> captor = ArgumentCaptor.forClass(ChallengeMemberSummary.class);
        verify(summaryRepository).save(captor.capture());
        ChallengeMemberSummary saved = captor.getValue();
        assertThat(saved.getAcceptedCount()).isEqualTo(10);
        assertThat(saved.getRevision()).isEqualTo(12);
        assertThat(saved.getLastCompletedAt()).isEqualTo(java.time.LocalDateTime.of(2026, 6, 29, 0, 0));
        verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 10.0);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("routine.execution.completed 필수 집계 필드가 누락되면 예외를 던져 재시도 대상으로 남긴다")
    void processExecutionCompleted_whenRequiredFieldMissing_throws() {
        String payload = """
                {"eventId":"evt-3","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,
                 "completedCount":10}""";
        ChallengeInbox inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_COMPLETED, payload);
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        assertThatThrownBy(() -> processor.processInbox(1L))
                .isInstanceOf(BusinessException.class);
        verify(rankingRedisRepository, never())
                .updateScore(org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyDouble());
    }

    @Test
    @DisplayName("이미 PROCESSED 상태면 재처리하지 않는다")
    void processInbox_whenAlreadyProcessed_skips() {
        ChallengeInbox inbox = receivedInbox(KafkaTopic.CHALLENGE_MEMBER_JOINED, "{}");
        inbox.markProcessed(Instant.parse("2026-06-30T00:00:00Z").atZone(ZoneOffset.UTC).toLocalDateTime());
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        processor.processInbox(1L);

        verify(summaryRepository, never())
                .findByChallengeIdAndUserId(org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyLong());
    }

    @Test @DisplayName("낮거나 같은 revision은 summary와 Redis를 되돌리지 않는다")
    void processInbox_staleRevision_skips() {
        var summary = ChallengeMemberSummary.create(CHALLENGE_ID, USER_ID);
        summary.applyAcceptedCount(120, 12, java.time.LocalDateTime.of(2026, 6, 30, 0, 0));
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.of(summary));
        for (long revision : new long[]{11, 12}) {
            var inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_CANCELLED,
                    "{\"challengeId\":7,\"userId\":42,\"acceptedCount\":1,\"reachedAt\":\"2026-06-28T00:00:00Z\",\"revision\":" + revision
                            + ",\"occurredAt\":\"2026-06-29T00:00:00Z\"}");
            when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
            processor.processInbox(1L);
            assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
        }
        assertThat(summary.getAcceptedCount()).isEqualTo(120);
        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);
        verify(summaryRepository, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test @DisplayName("탈퇴 멤버의 최신 취소 이벤트는 집계만 갱신하고 ZSET을 복원하지 않는다")
    void processInbox_leftMember_updatesOnlySummary() {
        when(member.getStatus()).thenReturn(com.routinely.challenge_service.domain.member.MembershipStatus.LEFT);
        var inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_CANCELLED,
                "{\"challengeId\":7,\"userId\":42,\"acceptedCount\":101,\"reachedAt\":\"2026-06-29T00:00:00Z\",\"revision\":13,\"occurredAt\":\"2026-06-30T00:00:00Z\"}");
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
        processor.processInbox(1L);
        var captor = ArgumentCaptor.forClass(ChallengeMemberSummary.class);
        verify(summaryRepository).save(captor.capture());
        assertThat(captor.getValue().getAcceptedCount()).isEqualTo(101);
        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);
    }

    @Test @DisplayName("최신 취소 이벤트는 감소한 인정 횟수를 ZADD로 덮어쓴다")
    void processInbox_cancelled_replacesScore() {
        var summary = ChallengeMemberSummary.create(CHALLENGE_ID, USER_ID);
        summary.applyAcceptedCount(4, 10, java.time.LocalDateTime.of(2026, 6, 29, 0, 0));
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.of(summary));
        var inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_CANCELLED,
                "{\"challengeId\":7,\"userId\":42,\"acceptedCount\":3,\"reachedAt\":\"2026-06-28T00:00:00Z\",\"revision\":11,\"occurredAt\":\"2026-06-30T00:00:00Z\"}");
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
        processor.processInbox(1L);
        assertThat(summary.getAcceptedCount()).isEqualTo(3);
        verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 3);
    }

    @Test @DisplayName("도달 시각은 추론하지 않고 스냅샷의 reachedAt을 그대로 반영한다 — 역순 도착에도 같은 결과")
    void processInbox_reachedAtFromSnapshot_orderIndependent() {
        var summary = ChallengeMemberSummary.create(CHALLENGE_ID, USER_ID);
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.of(summary));
        // rev11 = 금요일 캡 초과 완료(도달은 여전히 수요일), rev10 = 수요일 3회 도달 — 역순으로 도착
        for (String json : new String[]{
                "{\"challengeId\":7,\"userId\":42,\"acceptedCount\":3,\"reachedAt\":\"2026-06-24T00:00:00Z\",\"revision\":11}",
                "{\"challengeId\":7,\"userId\":42,\"acceptedCount\":3,\"reachedAt\":\"2026-06-24T00:00:00Z\",\"revision\":10}"}) {
            var inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_COMPLETED, json);
            when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
            processor.processInbox(1L);
        }

        assertThat(summary.getRevision()).isEqualTo(11);
        assertThat(summary.getLastCompletedAt()).isEqualTo(java.time.LocalDateTime.of(2026, 6, 24, 0, 0));
    }

    @Test @DisplayName("0회로 내려간 스냅샷은 도달 시각을 null로 덮어쓴다")
    void processInbox_zeroSnapshot_clearsReachedAt() {
        var summary = ChallengeMemberSummary.create(CHALLENGE_ID, USER_ID);
        summary.applyAcceptedCount(1, 10, java.time.LocalDateTime.of(2026, 6, 24, 0, 0));
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID)).thenReturn(Optional.of(summary));
        var inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_CANCELLED,
                "{\"challengeId\":7,\"userId\":42,\"acceptedCount\":0,\"reachedAt\":null,\"revision\":11}");
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        processor.processInbox(1L);

        assertThat(summary.getAcceptedCount()).isZero();
        assertThat(summary.getLastCompletedAt()).isNull();
        verify(rankingRedisRepository).updateScore(CHALLENGE_ID, USER_ID, 0);
    }

    @Test @DisplayName("acceptedCount와 reachedAt이 짝을 이루지 않으면 재시도 대상으로 남긴다")
    void processInbox_countAndReachedAtMismatch_throws() {
        for (String json : new String[]{
                "{\"challengeId\":7,\"userId\":42,\"acceptedCount\":3,\"revision\":11}",
                "{\"challengeId\":7,\"userId\":42,\"acceptedCount\":0,\"reachedAt\":\"2026-06-24T00:00:00Z\",\"revision\":11}"}) {
            var inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_COMPLETED, json);
            when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

            assertThatThrownBy(() -> processor.processInbox(1L))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("reachedAt");
        }
        org.mockito.Mockito.verifyNoInteractions(rankingRedisRepository);
    }

    @Test @DisplayName("cancelled 필수 필드 누락 오류는 cancelled 토픽명으로 보고한다")
    void processExecutionCancelled_whenRequiredFieldMissing_reportsCancelledTopic() {
        var inbox = receivedInbox(KafkaTopic.ROUTINE_EXECUTION_CANCELLED,
                "{\"eventId\":\"evt-9\",\"challengeId\":7,\"userId\":42}");
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));

        assertThatThrownBy(() -> processor.processInbox(1L))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining(KafkaTopic.ROUTINE_EXECUTION_CANCELLED);
    }

    private void process(String eventType, String payload,
                         com.routinely.challenge_service.domain.member.MembershipStatus memberStatus) {
        when(member.getStatus()).thenReturn(memberStatus);
        ChallengeInbox inbox = receivedInbox(eventType, payload);
        when(inboxRepository.findById(1L)).thenReturn(Optional.of(inbox));
        processor.processInbox(1L);
        assertThat(inbox.getStatus()).isEqualTo(InboxStatus.PROCESSED);
    }

    /** summary 저장소를 메모리 한 칸으로 흉내 낸다 — 저장한 행이 다음 조회에 보인다. */
    private java.util.concurrent.atomic.AtomicReference<ChallengeMemberSummary> summaryKeptInMemory() {
        var saved = new java.util.concurrent.atomic.AtomicReference<ChallengeMemberSummary>();
        when(summaryRepository.findByChallengeIdAndUserId(CHALLENGE_ID, USER_ID))
                .thenAnswer(invocation -> Optional.ofNullable(saved.get()));
        when(summaryRepository.save(org.mockito.ArgumentMatchers.any(ChallengeMemberSummary.class)))
                .thenAnswer(invocation -> {
                    saved.set(invocation.getArgument(0));
                    return invocation.getArgument(0);
                });
        return saved;
    }

    private static String joinedPayload(String eventId) {
        return """
                {"eventId":"%s","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,
                 "challengeName":"5km 러닝","userId":42,"role":"MEMBER"}""".formatted(eventId);
    }

    private static String leftPayload(String eventId, String challengeStatus) {
        return """
                {"eventId":"%s","occurredAt":"2026-06-30T00:00:00Z","challengeId":7,"userId":42,
                 "reason":"LEFT","challengeStatus":"%s"}""".formatted(eventId, challengeStatus);
    }

    private ChallengeInbox receivedInbox(String eventType, String payload) {
        return ChallengeInbox.received("msg-id", eventType, payload, "CHALLENGE", CHALLENGE_ID,
                LocalDateTime.parse("2026-06-30T09:00:00"));
    }
}
