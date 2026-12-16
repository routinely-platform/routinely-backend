package com.routinely.routine_service.application.challenge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.core.constant.KafkaTopics;
import com.routinely.jpa.config.JpaAuditingConfig;
import com.routinely.routine_service.application.event.RoutineEventPublisherImpl;
import com.routinely.routine_service.application.execution.AcceptedCountCalculator;
import com.routinely.routine_service.application.execution.ChallengeBackfillProperties;
import com.routinely.routine_service.application.execution.RoutineExecutionService;
import com.routinely.routine_service.application.execution.RoutineExecutionServiceImpl;
import com.routinely.routine_service.application.execution.dto.ExecutionResult;
import com.routinely.routine_service.application.execution.dto.ExecutionViewStatus;
import com.routinely.routine_service.application.inbox.RoutineInboxProcessor;
import com.routinely.routine_service.domain.execution.RoutineExecution;
import com.routinely.routine_service.domain.execution.RoutineExecutionRepository;
import com.routinely.storage.FileStorage;
import com.routinely.routine_service.domain.inbox.InboxStatus;
import com.routinely.routine_service.domain.inbox.RoutineInbox;
import com.routinely.routine_service.domain.inbox.RoutineInboxRepository;
import com.routinely.routine_service.domain.outbox.RoutineOutbox;
import com.routinely.routine_service.domain.outbox.RoutineOutboxRepository;
import com.routinely.routine_service.domain.routine.Routine;
import com.routinely.routine_service.domain.routine.RoutineRepository;
import com.routinely.routine_service.infrastructure.kafka.ChallengeMemberLeftConsumer;
import com.routinely.routine_service.infrastructure.kafka.ChallengeStartedConsumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * {@code challenge.member.left} 수신 → Inbox → 처리기 → 루틴 비활성화 + 알림 예약, PostgreSQL에서 검증한다. (#158)
 *
 * <p>처리는 {@code processInbox()}가 자기 트랜잭션으로 커밋해야 롤백 · 재시도를 볼 수 있어 테스트 트랜잭션을 끈다.
 */
@Import({JpaAuditingConfig.class, ChallengeStartedConsumer.class, ChallengeMemberLeftConsumer.class,
        RoutineInboxProcessor.class, ChallengeStartedHandler.class, ChallengeMemberLeftHandler.class,
        RoutineEventPublisherImpl.class, RoutineExecutionServiceImpl.class, AcceptedCountCalculator.class,
        ChallengeMemberLeftIntegrationTest.Config.class})
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("challenge.member.left 소비 → 챌린지 루틴 비활성화")
class ChallengeMemberLeftIntegrationTest {

    private static final long CHALLENGE_ID = 5L;
    private static final long LEAVER = 200L;
    private static final LocalDate START = LocalDate.of(2026, 11, 9);
    private static final LocalDate END = LocalDate.of(2026, 12, 8);
    /** 기준 오늘 — 챌린지 진행 중(START ~ END 사이), 탈퇴 이벤트 occurredAt과 같은 날. */
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 20);
    /** RoutineInboxProcessor.MAX_RETRY — 이 횟수를 넘는 실패 기록에서 FAILED가 된다. */
    private static final int MAX_RETRY = 5;

    @TestConfiguration
    static class Config {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        Clock clock() {
            return Clock.fixed(Instant.parse("2026-11-20T03:00:00Z"), ZoneId.of("Asia/Seoul"));
        }

        @Bean
        FileStorage fileStorage() {
            return mock(FileStorage.class);
        }

        @Bean
        ChallengeBackfillProperties challengeBackfillProperties() {
            return new ChallengeBackfillProperties(3);
        }
    }

    @Autowired ChallengeStartedConsumer startedConsumer;
    @Autowired ChallengeMemberLeftConsumer leftConsumer;
    @Autowired RoutineInboxProcessor processor;
    @Autowired RoutineInboxRepository inboxRepository;
    @Autowired RoutineRepository routineRepository;
    @Autowired RoutineOutboxRepository outboxRepository;
    @Autowired RoutineExecutionRepository executionRepository;
    @Autowired RoutineExecutionService executionService;
    @MockitoSpyBean RoutineEventPublisherImpl eventPublisher;

    @AfterEach
    void cleanUp() {
        outboxRepository.deleteAll();
        executionRepository.deleteAll();
        routineRepository.deleteAll();
        inboxRepository.deleteAll();
    }

    private Long receiveStarted() {
        String message = """
                {"eventId":"evt-started","occurredAt":"2026-11-09T00:00:00Z","challengeId":%d,\
                "challengeName":"30일 러닝 챌린지","startedAt":"%s","endedAt":"%s",\
                "routineTitle":"저녁 러닝 30분","categoryCode":"EXERCISE","scheduleType":"DAILY",\
                "daysOfWeek":null,"targetCount":null,"leaderUserId":100,\
                "members":[{"userId":100,"joinedAt":"2026-11-01"},{"userId":%d,"joinedAt":"2026-11-02"}]}"""
                .formatted(CHALLENGE_ID, START, END, LEAVER);
        startedConsumer.consume(new ConsumerRecord<>(KafkaTopics.CHALLENGE_STARTED, 0, 0L, null, message));
        return latestReceived();
    }

    private Long receiveLeft(String eventId, String challengeStatus) {
        String message = """
                {"eventId":"%s","occurredAt":"2026-11-20T00:00:00Z","challengeId":%d,"userId":%d,\
                "reason":"LEFT","challengeStatus":"%s"}""".formatted(eventId, CHALLENGE_ID, LEAVER, challengeStatus);
        leftConsumer.consume(new ConsumerRecord<>(KafkaTopics.CHALLENGE_MEMBER_LEFT, 0, 0L, null, message));
        return latestReceived();
    }

    private Long latestReceived() {
        return inboxRepository.findIdsByStatus(InboxStatus.RECEIVED, PageRequest.of(0, 100)).getLast();
    }

    private Routine routineOf(long userId) {
        return routineRepository.findAll().stream()
                .filter(r -> r.getChallengeId() == CHALLENGE_ID && r.getUserId() == userId)
                .findFirst().orElseThrow();
    }

    private List<RoutineOutbox> outboxesOf(Routine routine) {
        return outboxRepository.findAll().stream()
                .filter(o -> o.getAggregateId().equals(routine.getId()))
                .sorted(Comparator.comparing(RoutineOutbox::getId))
                .toList();
    }

    /** 스파이는 트랜잭션 프록시 안쪽에 있다 — 프록시로 스텁하면 MANDATORY 검사에 걸리므로 대상 객체로 스텁한다. */
    private RoutineEventPublisherImpl spiedPublisher() {
        return AopTestUtils.getUltimateTargetObject(eventPublisher);
    }

    private InboxStatus statusOf(Long inboxId) {
        return inboxRepository.findById(inboxId).orElseThrow().getStatus();
    }

    @Test
    @DisplayName("진행중_탈퇴면_그_멤버_루틴만_비활성화하고_active_false_알림예약을_쌓는다_실행기록조회에는_남는다")
    void left_active_deactivatesOnlyLeaver() throws Exception {
        processor.processInbox(receiveStarted());

        Long leftId = receiveLeft("evt-left", "ACTIVE");
        processor.processInbox(leftId);

        Routine leaver = routineOf(LEAVER);
        assertThat(leaver.isActive()).isFalse();
        assertThat(routineOf(100L).isActive()).isTrue();
        assertThat(statusOf(leftId)).isEqualTo(InboxStatus.PROCESSED);

        List<RoutineOutbox> outboxes = outboxesOf(leaver);
        assertThat(outboxes).hasSize(2);
        assertThat(outboxes.getLast().getEventType()).isEqualTo("routine.notification.scheduled");
        // JSONB가 공백을 넣어 저장하므로 문자열 비교 대신 파싱해 본다
        assertThat(new ObjectMapper().readTree(outboxes.getLast().getPayload()).get("active").asBoolean()).isFalse();

        // 하드 삭제하지 않는다 — 실행 기록 조회 대상(기간이 겹치는 루틴)에는 그대로 남는다
        assertThat(routineRepository.findForExecutionDerivation(LEAVER, null, START, END))
                .extracting(Routine::getId).containsExactly(leaver.getId());
    }

    @Test
    @DisplayName("시작전_탈퇴이벤트가_재참여와_started뒤에_처리돼도_재참여멤버의_루틴은_켜져있다")
    void left_waiting_processedAfterRejoinAndStarted_keepsRoutine() {
        // WAITING 탈퇴 → WAITING 재참여 → started(재참여 멤버 포함) 순서로 일어났고, 옛 left가 가장 늦게 처리된다
        Long leftId = receiveLeft("evt-left-waiting", "WAITING");
        Long startedId = receiveStarted();
        processor.processInbox(startedId);

        processor.processInbox(leftId);

        assertThat(routineOf(LEAVER).isActive()).isTrue();
        assertThat(outboxesOf(routineOf(LEAVER))).hasSize(1);
        assertThat(statusOf(leftId)).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("진행중_탈퇴가_started보다_먼저_처리되면_재시도로_남고_started뒤에_비활성화된다")
    void left_active_beforeStarted_retriesThenDeactivates() {
        Long leftId = receiveLeft("evt-left", "ACTIVE");

        assertThatThrownBy(() -> processor.processInbox(leftId)).hasMessageContaining("challenge.started");
        processor.recordFailure(leftId, "started 미처리");
        RoutineInbox afterFailure = inboxRepository.findById(leftId).orElseThrow();
        assertThat(afterFailure.getStatus()).isEqualTo(InboxStatus.RECEIVED);
        assertThat(afterFailure.getRetryCount()).isEqualTo(1);

        processor.processInbox(receiveStarted());
        processor.processInbox(leftId);

        assertThat(routineOf(LEAVER).isActive()).isFalse();
        assertThat(statusOf(leftId)).isEqualTo(InboxStatus.PROCESSED);
    }

    @Test
    @DisplayName("started가_끝내_오지않으면_재시도한도를_넘긴_실패기록에서_FAILED가된다")
    void left_active_startedNeverArrives_failsAfterMaxRetry() {
        Long leftId = receiveLeft("evt-left", "ACTIVE");

        for (int attempt = 1; attempt <= MAX_RETRY + 1; attempt++) {
            assertThatThrownBy(() -> processor.processInbox(leftId)).isNotNull();
            processor.recordFailure(leftId, "started 미처리");
            assertThat(statusOf(leftId))
                    .isEqualTo(attempt <= MAX_RETRY ? InboxStatus.RECEIVED : InboxStatus.FAILED);
        }
    }

    @Test
    @DisplayName("같은_left를_다시_받거나_처리된_Inbox를_다시_처리해도_알림예약은_한번이다")
    void left_duplicate_isIdempotent() {
        processor.processInbox(receiveStarted());
        Long leftId = receiveLeft("evt-left", "ACTIVE");
        receiveLeft("evt-left", "ACTIVE");

        processor.processInbox(leftId);
        processor.processInbox(leftId);

        assertThat(inboxRepository.findAll()).filteredOn(i -> i.getMessageId().equals("evt-left")).hasSize(1);
        assertThat(outboxesOf(routineOf(LEAVER))).hasSize(2);
    }

    @Test
    @DisplayName("탈퇴해도_지난_완료기록은_조회에_남고_PENDING_MISSED_파생은_사라진다")
    void left_active_keepsCompletedHistory_andStopsDerivation() {
        processor.processInbox(receiveStarted());
        Routine routine = routineOf(LEAVER);
        LocalDate doneDay = START.plusDays(1);
        executionRepository.saveAndFlush(RoutineExecution.completed(routine.getId(), LEAVER, doneDay,
                LocalDateTime.of(doneDay, java.time.LocalTime.of(21, 0))));

        List<ExecutionResult> before = executionService.getMyExecutions(LEAVER, routine.getId(), null, START, TODAY);
        assertThat(before).extracting(ExecutionResult::status)
                .contains(ExecutionViewStatus.COMPLETED, ExecutionViewStatus.MISSED, ExecutionViewStatus.PENDING);

        processor.processInbox(receiveLeft("evt-left", "ACTIVE"));

        List<ExecutionResult> after = executionService.getMyExecutions(LEAVER, routine.getId(), null, START, TODAY);
        assertThat(after).singleElement().satisfies(row -> {
            assertThat(row.scheduledDate()).isEqualTo(doneDay);
            assertThat(row.status()).isEqualTo(ExecutionViewStatus.COMPLETED);
            assertThat(row.backfillable()).isFalse();
        });
    }

    @Test
    @DisplayName("비활성화와_알림예약_적재_뒤에_예외가_나면_전부_롤백되고_Inbox는_RECEIVED로_남는다")
    void left_active_failureAfterOutboxInsert_rollsBackEverything() {
        processor.processInbox(receiveStarted());
        Routine before = routineOf(LEAVER);
        int outboxesBefore = outboxesOf(before).size();
        doAnswer(invocation -> {
            invocation.callRealMethod();   // 비활성화된 루틴으로 Outbox INSERT까지 마친 뒤
            throw new IllegalStateException("발행 뒤 실패 재현");
        }).when(spiedPublisher()).publishNotificationScheduled(any());
        Long leftId = receiveLeft("evt-left", "ACTIVE");

        assertThatThrownBy(() -> processor.processInbox(leftId)).isInstanceOf(IllegalStateException.class);

        assertThat(routineOf(LEAVER).isActive()).isTrue();
        assertThat(outboxesOf(before)).hasSize(outboxesBefore);
        assertThat(statusOf(leftId)).isEqualTo(InboxStatus.RECEIVED);
    }
}
