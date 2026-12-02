package com.routinely.challenge_service.presentation.rest.challenge.dto.request;

import com.routinely.challenge_service.domain.challenge.ChallengeSearchCondition;
import com.routinely.challenge_service.domain.challenge.ChallengeSort;
import com.routinely.web.query.EnumParam;
import com.routinely.web.query.QueryValues;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** {@code GET /api/v1/challenges}(공개 챌린지 목록)의 쿼리 파라미터(#225). 바인더는 {@link #FIELDS}만 읽는다. */
@Getter
@Setter
public class ChallengeListQuery extends PageQuery {

    public static final String[] FIELDS = {"page", "size", "keyword", "categoryCode", "sort"};

    private @Nullable String keyword;

    private @Nullable List<String> categoryCode;

    @EnumParam(type = ChallengeSort.class, message = "sort는 %s 중 하나여야 합니다.")
    private @Nullable String sort;

    public void setKeyword(@Nullable String keyword) {
        this.keyword = QueryValues.normalize(keyword);
    }

    public void setSort(@Nullable String sort) {
        this.sort = QueryValues.normalize(sort);
    }

    public ChallengeSearchCondition toCondition() {
        return new ChallengeSearchCondition(keyword, categoryCode, QueryValues.toEnum(sort, ChallengeSort.class));
    }
}
