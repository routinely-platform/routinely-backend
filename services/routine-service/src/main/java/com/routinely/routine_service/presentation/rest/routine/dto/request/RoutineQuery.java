package com.routinely.routine_service.presentation.rest.routine.dto.request;

import com.routinely.web.query.BooleanParam;
import com.routinely.web.query.LongParam;
import com.routinely.web.query.QueryValues;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** {@code GET /api/v1/routines}(내 루틴 목록)의 쿼리 파라미터(#225). 바인더는 {@link #FIELDS}만 읽는다. */
@Getter
@Setter
public class RoutineQuery {

    public static final String[] FIELDS = {"isActive", "challengeId"};

    @BooleanParam(message = "isActive는 true 또는 false여야 합니다.")
    private @Nullable String isActive;

    @LongParam(message = "challengeId는 숫자여야 합니다.")
    private @Nullable String challengeId;

    public void setIsActive(@Nullable String isActive) {
        this.isActive = QueryValues.normalize(isActive);
    }

    public void setChallengeId(@Nullable String challengeId) {
        this.challengeId = QueryValues.normalize(challengeId);
    }

    public @Nullable Boolean isActiveValue() {
        return QueryValues.toBoolean(isActive);
    }

    public @Nullable Long challengeIdValue() {
        return QueryValues.toLong(challengeId);
    }
}
