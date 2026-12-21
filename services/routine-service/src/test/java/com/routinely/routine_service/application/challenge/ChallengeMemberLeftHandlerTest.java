package com.routinely.routine_service.application.challenge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.schedule.ScheduleType;
import com.routinely.routine_service.application.event.RoutineEventPublisher;
import com.routinely.routine_service.domain.definition.RoutineDefinition;
import com.routinely.routine_service.domain.inbox.RoutineInbox;
import com.routinely.routine_service.domain.routine.Routine;
import com.routinely.routine_service.domain.routine.RoutineRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("ChallengeMemberLeftHandler")
class ChallengeMemberLeftHandlerTest {

    private static final long CHALLENGE_ID = 5L;
    private static final long USER_ID = 200L;

    private RoutineRepository routineRepository;
    private RoutineEventPublisher eventPublisher;
    private ChallengeMemberLeftHandler handler;

    @BeforeEach
    void setUp() {
        routineRepository = mock(RoutineRepository.class);
        eventPublisher = mock(RoutineEventPublisher.class);
        handler = new ChallengeMemberLeftHandler(routineRepository, eventPublisher, new ObjectMapper());
    }

    private static RoutineInbox inbox(String challengeStatus) {
        String status = challengeStatus == null ? "" : ",\"challengeStatus\":\"%s\"".formatted(challengeStatus);
        String payload = """
                {"eventId":"evt-left","occurredAt":"2026-11-20T00:00:00Z","challengeId":%d,"userId":%d,\
                "reason":"LEFT"%s}""".formatted(CHALLENGE_ID, USER_ID, status);
        return RoutineInbox.received("evt-left", "challenge.member.left", payload, "CHALLENGE", CHALLENGE_ID,
                LocalDateTime.of(2026, 11, 20, 9, 0));
    }

    private static Routine activeRoutine() {
        return Routine.forChallenge(CHALLENGE_ID, USER_ID,
                RoutineDefinition.of("저녁 러닝 30분", "EXERCISE", ScheduleType.DAILY, null, null),
                LocalDate.of(2026, 11, 9), LocalDate.of(2026, 12, 8));
    }

    private void givenRoutine(Routine routine) {
        when(routineRepository.findLockedByChallengeIdAndUserId(CHALLENGE_ID, USER_ID))
                .thenReturn(Optional.ofNullable(routine));
    }

    @Test
    @DisplayName("eventType은_challenge.member.left다")
    void eventType() {
        assertThat(handler.eventType()).isEqualTo("challenge.member.left");
    }

    @Test
    @DisplayName("시작전_탈퇴이벤트가_재참여뒤에_처리되면_재참여멤버의_루틴을_끄지않는다")
    void handle_waitingWithRoutine_keepsRejoinedRoutine() {
        Routine routine = activeRoutine();
        givenRoutine(routine);

        handler.handle(inbox("WAITING"));

        assertThat(routine.isActive()).isTrue();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    @DisplayName("시작전_탈퇴이고_루틴이없으면_아무것도하지않고_통과한다")
    void handle_waitingWithoutRoutine_noOp() {
        givenRoutine(null);

        handler.handle(inbox("WAITING"));

        verifyNoInteractions(eventPublisher);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"ACTIVE", "ENDED"})
    @DisplayName("시작뒤_탈퇴이고_루틴이있으면_잠금조회로읽어_비활성화하고_active_false로_알림예약을_쌓는다")
    void handle_startedWithRoutine_deactivatesAndPublishes(String status) {
        Routine routine = activeRoutine();
        givenRoutine(routine);
        // 발행 시점에 이미 비활성이어야 페이로드에 active=false가 실린다
        doAnswer(invocation -> {
            assertThat(((Routine) invocation.getArgument(0)).isActive()).isFalse();
            return null;
        }).when(eventPublisher).publishNotificationScheduled(any());

        handler.handle(inbox(status));

        assertThat(routine.isActive()).isFalse();
        verify(routineRepository).findLockedByChallengeIdAndUserId(CHALLENGE_ID, USER_ID);
        verify(eventPublisher).publishNotificationScheduled(routine);
    }

    @ParameterizedTest(name = "{index}")
    @ValueSource(strings = {
            // #159 이전 — 두 키가 없다
            "{\"eventId\":\"evt-left\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\"}",
            // 승계 없음 — null
            "{\"eventId\":\"evt-left\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\",\"newLeaderUserId\":null,\"challengeName\":\"저녁 러닝\"}",
            // 승계 있음 — 값
            "{\"eventId\":\"evt-left\",\"occurredAt\":\"2026-11-20T00:00:00Z\",\"challengeId\":5,\"userId\":200,\"reason\":\"LEFT\",\"challengeStatus\":\"ACTIVE\",\"newLeaderUserId\":201,\"challengeName\":\"저녁 러닝\"}"
    })
    @DisplayName("newLeaderUserId_challengeName이_없거나_null이거나_값이어도_같은규칙으로_루틴을_끈다(#159)")
    void handle_leaderSuccessionFields_oldNullOrValue_deactivates(String payload) {
        Routine routine = activeRoutine();
        givenRoutine(routine);

        handler.handle(RoutineInbox.received("evt-left", "challenge.member.left", payload, "CHALLENGE", CHALLENGE_ID,
                LocalDateTime.of(2026, 11, 20, 9, 0)));

        assertThat(routine.isActive()).isFalse();
        verify(eventPublisher).publishNotificationScheduled(routine);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"ACTIVE", "ENDED"})
    @DisplayName("시작뒤_탈퇴인데_루틴이없으면_started미처리로보고_예외를던져_재시도시킨다")
    void handle_startedWithoutRoutine_throwsForRetry(String status) {
        givenRoutine(null);

        assertThatThrownBy(() -> handler.handle(inbox(status)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("challenge.started");
        verifyNoInteractions(eventPublisher);
    }

    @Test
    @DisplayName("이미_비활성인_루틴이어도_active_false_알림예약을_다시쌓는다")
    void handle_alreadyInactive_publishesAgain() {
        Routine routine = activeRoutine();
        routine.deactivate();
        givenRoutine(routine);

        handler.handle(inbox("ACTIVE"));

        assertThat(routine.isActive()).isFalse();
        verify(eventPublisher).publishNotificationScheduled(routine);
    }

    @Test
    @DisplayName("challengeStatus가_없으면_루틴을_조회하지않고_실패한다")
    void handle_missingStatus_throws() {
        assertThatThrownBy(() -> handler.handle(inbox(null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("필수 필드");
        verifyNoInteractions(routineRepository, eventPublisher);
    }
}
