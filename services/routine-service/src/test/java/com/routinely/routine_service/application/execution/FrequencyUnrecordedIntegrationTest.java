package com.routinely.routine_service.application.execution;

import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.schedule.ScheduleType;
import com.routinely.jpa.config.JpaAuditingConfig;
import com.routinely.routine_service.application.execution.dto.CompleteExecutionCommand;
import com.routinely.routine_service.application.execution.dto.ExecutionResult;
import com.routinely.routine_service.application.execution.dto.ExecutionViewStatus;
import com.routinely.routine_service.domain.definition.RoutineDefinition;
import com.routinely.routine_service.domain.execution.ExecutionStatus;
import com.routinely.routine_service.domain.routine.Routine;
import com.routinely.routine_service.domain.routine.RoutineRepository;
import com.routinely.storage.FileStorage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * #221 — 빈도형의 지난 미완료일이 UNRECORDED 행으로 내려오고, 그 backfillable이 실제 완료 결과와 맞는지
 * PostgreSQL(Testcontainers, test 프로파일)에서 확인한다. 저장된 행은 여전히 COMPLETED뿐이다.
 *
 * <p>기준: 오늘 2026-11-30(월, 서울), 챌린지 기간 11/16~12/13, 백필 창 3일(11/27~11/30).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import({JpaAuditingConfig.class, RoutineExecutionServiceImpl.class, AcceptedCountCalculator.class,
        com.routinely.routine_service.application.event.RoutineEventPublisherImpl.class,
        FrequencyUnrecordedIntegrationTest.Config.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("빈도형 지난 날 UNRECORDED — PostgreSQL 통합")
class FrequencyUnrecordedIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 30);
    private static final Long USER_ID = 1L;

    @Autowired RoutineExecutionService service;
    @Autowired RoutineRepository routines;
    @Autowired JdbcTemplate jdbc;

    @TestConfiguration
    static class Config {
        @Bean com.fasterxml.jackson.databind.ObjectMapper objectMapper() { return new com.fasterxml.jackson.databind.ObjectMapper(); }
        @Bean Clock clock() { return Clock.fixed(Instant.parse("2026-11-30T03:00:00Z"), ZoneId.of("Asia/Seoul")); }
        @Bean FileStorage fileStorage() { return mock(FileStorage.class); }
        @Bean ChallengeBackfillProperties challengeBackfillProperties() { return new ChallengeBackfillProperties(3); }
    }

    @BeforeEach
    @AfterEach
    void cleanDatabase() {
        jdbc.update("DELETE FROM routine_outbox");
        jdbc.update("DELETE FROM feed_reactions");
        jdbc.update("DELETE FROM feed_cards");
        jdbc.update("DELETE FROM routine_executions");
        jdbc.update("DELETE FROM routines");
    }

    private Long challengeWeekly() {
        return routines.saveAndFlush(Routine.forChallenge(5L, USER_ID,
                RoutineDefinition.of("주 3회 운동", "EXERCISE", ScheduleType.WEEKLY_COUNT, null, 3),
                LocalDate.of(2026, 11, 16), LocalDate.of(2026, 12, 13))).getId();
    }

    private Map<LocalDate, ExecutionResult> rows(Long routineId, LocalDate from, LocalDate to) {
        return service.getMyExecutions(USER_ID, routineId, null, from, to).stream()
                .collect(Collectors.toMap(ExecutionResult::scheduledDate, Function.identity()));
    }

    private void complete(Long routineId, LocalDate date) {
        service.completeAfterChallengeCheck(new CompleteExecutionCommand(routineId, USER_ID, date, null, null, null, null));
    }

    @Test
    @DisplayName("챌린지빈도형의_지난날은UNRECORDED로내려오고_true인날은완료되며_false인날은창초과로거부된다")
    void unrecordedRows_matchCompletion() {
        Long id = challengeWeekly();
        complete(id, LocalDate.of(2026, 11, 29));

        Map<LocalDate, ExecutionResult> before = rows(id, LocalDate.of(2026, 11, 23), TODAY);

        assertThat(before.get(LocalDate.of(2026, 11, 29)).status()).isEqualTo(ExecutionViewStatus.COMPLETED);
        assertThat(before.get(TODAY).status()).isEqualTo(ExecutionViewStatus.PENDING);
        assertThat(before.get(LocalDate.of(2026, 11, 28)))
                .satisfies(row -> {
                    assertThat(row.status()).isEqualTo(ExecutionViewStatus.UNRECORDED);
                    assertThat(row.backfillable()).isTrue();
                });
        assertThat(before.get(LocalDate.of(2026, 11, 26)))
                .satisfies(row -> {
                    assertThat(row.status()).isEqualTo(ExecutionViewStatus.UNRECORDED);
                    assertThat(row.backfillable()).isFalse();
                });

        complete(id, LocalDate.of(2026, 11, 28));
        assertThatThrownBy(() -> complete(id, LocalDate.of(2026, 11, 26)))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EXECUTION_BACKFILL_WINDOW_EXCEEDED));

        assertThat(rows(id, LocalDate.of(2026, 11, 28), LocalDate.of(2026, 11, 28)).get(LocalDate.of(2026, 11, 28)).status())
                .isEqualTo(ExecutionViewStatus.COMPLETED);
        // 표시 상태는 저장되지 않는다 — DB에는 완료 두 건만 있다
        assertThat(jdbc.queryForList("SELECT DISTINCT status FROM routine_executions", String.class))
                .containsExactly("COMPLETED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM routine_executions", Integer.class)).isEqualTo(2);
    }

    @Test
    @DisplayName("status=COMPLETED필터는_UNRECORDED행을섞지않는다")
    void completedFilter_excludesUnrecorded() {
        Long id = challengeWeekly();
        complete(id, LocalDate.of(2026, 11, 28));

        List<ExecutionResult> results =
                service.getMyExecutions(USER_ID, id, ExecutionStatus.COMPLETED, LocalDate.of(2026, 11, 16), TODAY);

        assertThat(results).extracting(ExecutionResult::scheduledDate).containsExactly(LocalDate.of(2026, 11, 28));
    }
}
