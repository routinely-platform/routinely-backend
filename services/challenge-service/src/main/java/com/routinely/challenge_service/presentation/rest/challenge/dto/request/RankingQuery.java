package com.routinely.challenge_service.presentation.rest.challenge.dto.request;

import com.routinely.web.query.IntParam;
import com.routinely.web.query.QueryValues;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** {@code GET /api/v1/challenges/{id}/ranking}의 쿼리 파라미터(#225). 기본 3, 1~200. 바인더는 {@link #FIELDS}만 읽는다. */
@Getter
@Setter
public class RankingQuery {

    public static final String[] FIELDS = {"limit"};

    private static final String DEFAULT_LIMIT = "3";

    // "limit는 숫자 · 필수"와 "limit은 범위" — 조사가 다른 기존 문구를 그대로 둔다
    @Schema(type = "string", defaultValue = DEFAULT_LIMIT)
    @IntParam(message = "limit는 숫자여야 합니다.", blankMessage = "limit는 필수입니다.",
            min = 1, minMessage = "limit은 1 이상이어야 합니다.",
            max = 200, maxMessage = "limit은 200 이하여야 합니다.")
    private @Nullable String limit = DEFAULT_LIMIT;

    public void setLimit(@Nullable String limit) {
        this.limit = QueryValues.normalize(limit, DEFAULT_LIMIT);
    }

    /** 검증을 통과한 뒤에만 부른다. */
    public int limitValue() {
        return QueryValues.toInt(limit);
    }
}
