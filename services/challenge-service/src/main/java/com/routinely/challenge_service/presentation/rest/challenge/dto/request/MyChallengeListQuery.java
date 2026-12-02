package com.routinely.challenge_service.presentation.rest.challenge.dto.request;

import com.routinely.challenge_service.domain.challenge.ChallengeLifecycleStatus;
import com.routinely.challenge_service.domain.challenge.MyChallengeSearchCondition;
import com.routinely.challenge_service.domain.challenge.MyChallengeSort;
import com.routinely.web.query.EnumParam;
import com.routinely.web.query.QueryValues;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * {@code GET /api/v1/challenges/me}(참여 중인 챌린지)의 쿼리 파라미터(#225). 바인더는 {@link #FIELDS}만 읽는다.
 *
 * <p>{@code status=ENDED&sort=END_IMMINENT} 같은 값 조합 규칙은 조회 규칙이라 서비스에 둔다(이슈 범위 밖).
 */
@Getter
@Setter
public class MyChallengeListQuery extends PageQuery {

    public static final String[] FIELDS = {"page", "size", "keyword", "categoryCode", "status", "sort"};

    private @Nullable String keyword;

    private @Nullable List<String> categoryCode;

    @EnumParam(type = ChallengeLifecycleStatus.class, message = "status는 %s 중 하나여야 합니다.")
    private @Nullable String status;

    @EnumParam(type = MyChallengeSort.class, message = "sort는 %s 중 하나여야 합니다.")
    private @Nullable String sort;

    public void setKeyword(@Nullable String keyword) {
        this.keyword = QueryValues.normalize(keyword);
    }

    public void setStatus(@Nullable String status) {
        this.status = QueryValues.normalize(status);
    }

    public void setSort(@Nullable String sort) {
        this.sort = QueryValues.normalize(sort);
    }

    public MyChallengeSearchCondition toCondition() {
        return new MyChallengeSearchCondition(keyword, categoryCode,
                QueryValues.toEnum(status, ChallengeLifecycleStatus.class),
                QueryValues.toEnum(sort, MyChallengeSort.class));
    }
}
