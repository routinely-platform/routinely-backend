package com.routinely.routine_service.application.execution;

import com.routinely.routine_service.application.execution.dto.ExecutionViewStatus;
import com.routinely.routine_service.domain.definition.RoutineDefinition;
import com.routinely.core.schedule.ScheduleType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ExecutionScheduleDeriver")
class ExecutionScheduleDeriverTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 7, 24); // 금요일
    private static final LocalDate YESTERDAY = TODAY.minusDays(1);
    private static final LocalDate TOMORROW = TODAY.plusDays(1);

    private static RoutineDefinition template(ScheduleType type, Short days, Integer count) {
        return RoutineDefinition.of("러닝", "EXERCISE", type, days, count);
    }

    /** 해당 날짜의 요일을 포함하는 비트마스크. */
    private static short maskOf(LocalDate date) {
        return (short) (1 << (date.getDayOfWeek().getValue() - 1));
    }

    /** 해당 날짜의 요일을 포함하지 않는 비트마스크. */
    private static short maskExcluding(LocalDate date) {
        return (short) (1 << (date.getDayOfWeek().getValue() % 7));
    }

    @Nested
    @DisplayName("DAILY")
    class Daily {
        private final RoutineDefinition t = template(ScheduleType.DAILY, null, null);

        @Test
        @DisplayName("오늘은_PENDING_과거는_MISSED_미래는_PENDING")
        void derivesEveryDay() {
            assertThat(ExecutionScheduleDeriver.deriveStatus(t, TODAY, TODAY)).contains(ExecutionViewStatus.PENDING);
            assertThat(ExecutionScheduleDeriver.deriveStatus(t, YESTERDAY, TODAY)).contains(ExecutionViewStatus.MISSED);
            assertThat(ExecutionScheduleDeriver.deriveStatus(t, TOMORROW, TODAY)).contains(ExecutionViewStatus.PENDING);
        }

        @Test
        @DisplayName("아무날이나_수행가능하다")
        void completableAnyDay() {
            assertThat(ExecutionScheduleDeriver.isCompletable(t, TODAY)).isTrue();
        }
    }

    @Nested
    @DisplayName("SPECIFIC_DAYS")
    class SpecificDays {

        @Test
        @DisplayName("지정요일이면_오늘PENDING_과거MISSED_미래PENDING")
        void dueDay_derivesLikeObligation() {
            RoutineDefinition today = template(ScheduleType.SPECIFIC_DAYS, maskOf(TODAY), null);
            RoutineDefinition yest = template(ScheduleType.SPECIFIC_DAYS, maskOf(YESTERDAY), null);
            RoutineDefinition tom = template(ScheduleType.SPECIFIC_DAYS, maskOf(TOMORROW), null);

            assertThat(ExecutionScheduleDeriver.deriveStatus(today, TODAY, TODAY)).contains(ExecutionViewStatus.PENDING);
            assertThat(ExecutionScheduleDeriver.deriveStatus(yest, YESTERDAY, TODAY)).contains(ExecutionViewStatus.MISSED);
            assertThat(ExecutionScheduleDeriver.deriveStatus(tom, TOMORROW, TODAY)).contains(ExecutionViewStatus.PENDING);
        }

        @Test
        @DisplayName("지정요일이아니면_어떤날도_표시하지않는다")
        void offDay_derivesNothing() {
            RoutineDefinition today = template(ScheduleType.SPECIFIC_DAYS, maskExcluding(TODAY), null);
            RoutineDefinition yest = template(ScheduleType.SPECIFIC_DAYS, maskExcluding(YESTERDAY), null);
            RoutineDefinition tom = template(ScheduleType.SPECIFIC_DAYS, maskExcluding(TOMORROW), null);

            assertThat(ExecutionScheduleDeriver.deriveStatus(today, TODAY, TODAY)).isEmpty();
            assertThat(ExecutionScheduleDeriver.deriveStatus(yest, YESTERDAY, TODAY)).isEmpty();
            assertThat(ExecutionScheduleDeriver.deriveStatus(tom, TOMORROW, TODAY)).isEmpty();
        }

        @Test
        @DisplayName("지정요일만_수행가능하다")
        void completableOnlyOnDueDay() {
            assertThat(ExecutionScheduleDeriver.isCompletable(
                    template(ScheduleType.SPECIFIC_DAYS, maskOf(TODAY), null), TODAY)).isTrue();
            assertThat(ExecutionScheduleDeriver.isCompletable(
                    template(ScheduleType.SPECIFIC_DAYS, maskExcluding(TODAY), null), TODAY)).isFalse();
        }
    }

    @Nested
    @DisplayName("빈도형(WEEKLY_COUNT/MONTHLY_COUNT)")
    class CountTypes {

        private static final ScheduleType[] COUNT_TYPES = {ScheduleType.WEEKLY_COUNT, ScheduleType.MONTHLY_COUNT};

        @Test
        @DisplayName("오늘은_PENDING_그대로다")
        void today_pending() {
            for (ScheduleType type : COUNT_TYPES) {
                assertThat(ExecutionScheduleDeriver.deriveStatus(template(type, null, 3), TODAY, TODAY))
                        .as("%s 오늘", type).contains(ExecutionViewStatus.PENDING);
            }
        }

        @Test
        @DisplayName("지난날은_UNRECORDED다_결석(MISSED)이아니다(#221)")
        void past_unrecorded() {
            for (ScheduleType type : COUNT_TYPES) {
                RoutineDefinition t = template(type, null, 3);
                assertThat(ExecutionScheduleDeriver.deriveStatus(t, YESTERDAY, TODAY))
                        .as("%s 어제", type).contains(ExecutionViewStatus.UNRECORDED);
                assertThat(ExecutionScheduleDeriver.deriveStatus(t, TODAY.minusDays(30), TODAY))
                        .as("%s 30일 전", type).contains(ExecutionViewStatus.UNRECORDED);
            }
        }

        @Test
        @DisplayName("미래는_표시하지않는다(진행률로만표시)")
        void future_omitted() {
            for (ScheduleType type : COUNT_TYPES) {
                assertThat(ExecutionScheduleDeriver.deriveStatus(template(type, null, 3), TOMORROW, TODAY))
                        .as("%s 내일", type).isEmpty();
            }
        }

        @Test
        @DisplayName("아무날이나_수행가능하다")
        void completableAnyDay() {
            assertThat(ExecutionScheduleDeriver.isCompletable(
                    template(ScheduleType.WEEKLY_COUNT, null, 3), YESTERDAY)).isTrue();
        }
    }

    @Test
    @DisplayName("UNRECORDED는_빈도형에만붙는다_DAILY·지정형의지난날은_기존결과(MISSED·없음)를유지한다")
    void unrecordedOnlyForCountTypes() {
        assertThat(ExecutionScheduleDeriver.deriveStatus(template(ScheduleType.DAILY, null, null), YESTERDAY, TODAY))
                .contains(ExecutionViewStatus.MISSED);
        assertThat(ExecutionScheduleDeriver.deriveStatus(
                template(ScheduleType.SPECIFIC_DAYS, maskOf(YESTERDAY), null), YESTERDAY, TODAY))
                .contains(ExecutionViewStatus.MISSED);
        assertThat(ExecutionScheduleDeriver.deriveStatus(
                template(ScheduleType.SPECIFIC_DAYS, maskExcluding(YESTERDAY), null), YESTERDAY, TODAY))
                .isEmpty();
    }
}
