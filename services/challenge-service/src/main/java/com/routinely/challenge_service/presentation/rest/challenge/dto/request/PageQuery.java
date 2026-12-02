package com.routinely.challenge_service.presentation.rest.challenge.dto.request;

import com.routinely.web.query.IntParam;
import com.routinely.web.query.QueryValues;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

/**
 * 챌린지 목록 쿼리의 공통 페이지 파라미터(#225). 빈 값은 기본값(page 0 · size 20), 공백뿐인 값은 400이다.
 *
 * <p>{@code @Schema(type = "string")}을 함께 적어야 명세의 기본값이 문자열 {@code "0"}으로 나온다(숫자 0이 되지 않게).
 */
@Getter
@Setter
public abstract class PageQuery {

    @Schema(type = "string", defaultValue = "0")
    @IntParam(message = "page는 숫자여야 합니다.", min = 0, minMessage = "page는 0 이상이어야 합니다.",
            blankMessage = "page는 필수입니다.")
    private @Nullable String page = "0";

    @Schema(type = "string", defaultValue = "20")
    @IntParam(message = "size는 숫자여야 합니다.", min = 1, minMessage = "size는 1 이상이어야 합니다.",
            blankMessage = "size는 필수입니다.")
    private @Nullable String size = "20";

    public void setPage(@Nullable String page) {
        this.page = QueryValues.normalize(page, "0");
    }

    public void setSize(@Nullable String size) {
        this.size = QueryValues.normalize(size, "20");
    }

    /** 검증을 통과한 뒤에만 부른다. */
    public Pageable pageable() {
        return PageRequest.of(QueryValues.toInt(page), QueryValues.toInt(size));
    }
}
