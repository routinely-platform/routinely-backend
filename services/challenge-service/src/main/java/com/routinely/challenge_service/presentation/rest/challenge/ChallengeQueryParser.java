package com.routinely.challenge_service.presentation.rest.challenge;

import com.routinely.challenge_service.domain.challenge.ChallengeLifecycleStatus;
import com.routinely.challenge_service.domain.challenge.ChallengeSearchCondition;
import com.routinely.challenge_service.domain.challenge.ChallengeSort;
import com.routinely.challenge_service.domain.challenge.MyChallengeSearchCondition;
import com.routinely.challenge_service.domain.challenge.MyChallengeSort;
import com.routinely.core.exception.BusinessException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import static com.routinely.core.exception.ErrorCode.VALIDATION_FAILED;

/**
 * 챌린지 조회 API(공개 목록 · 내 목록 · 랭킹)의 쿼리 파라미터를 해석한다(#225).
 *
 * <p>컨트롤러는 원문을 {@code @RequestParam String}으로 받아 여기에 넘기고, 검증이 끝난 값을 받는다.
 * 실패하면 첫 오류 하나를 {@code BusinessException(VALIDATION_FAILED)}로 던진다.
 * page와 size는 둘 다 숫자로 바꾼 뒤에 범위를 본다 — {@code page=-1&size=abc}는 size의 숫자 오류가 먼저다.
 */
final class ChallengeQueryParser {

    static final int DEFAULT_RANKING_LIMIT = 3;
    static final int MAX_RANKING_LIMIT = 200;

    private ChallengeQueryParser() {
    }

    static Pageable pageable(@Nullable String page, @Nullable String size) {
        int parsedPage = parseInt(page, "page");
        int parsedSize = parseInt(size, "size");

        if (parsedPage < 0) {
            throw new BusinessException(VALIDATION_FAILED, "page는 0 이상이어야 합니다.");
        }
        if (parsedSize < 1) {
            throw new BusinessException(VALIDATION_FAILED, "size는 1 이상이어야 합니다.");
        }
        return PageRequest.of(parsedPage, parsedSize);
    }

    static ChallengeSearchCondition publicCondition(@Nullable String keyword, @Nullable List<String> categoryCode,
                                                    @Nullable String sort) {
        return new ChallengeSearchCondition(
                keyword,
                categoryCode,
                parseEnum(sort, ChallengeSort.class, "sort")
        );
    }

    static MyChallengeSearchCondition myCondition(@Nullable String keyword, @Nullable List<String> categoryCode,
                                                  @Nullable String status, @Nullable String sort) {
        return new MyChallengeSearchCondition(
                keyword,
                categoryCode,
                parseEnum(status, ChallengeLifecycleStatus.class, "status"),
                parseEnum(sort, MyChallengeSort.class, "sort")
        );
    }

    static int rankingLimit(@Nullable String limit) {
        int parsedLimit = parseInt(limit, "limit");
        if (parsedLimit < 1) {
            throw new BusinessException(VALIDATION_FAILED, "limit은 1 이상이어야 합니다.");
        }
        if (parsedLimit > MAX_RANKING_LIMIT) {
            throw new BusinessException(VALIDATION_FAILED, "limit은 %d 이하여야 합니다.".formatted(MAX_RANKING_LIMIT));
        }
        return parsedLimit;
    }

    /** 공백뿐이면 "필수입니다." — 빈 문자열은 {@code @RequestParam(defaultValue)}가 먼저 기본값으로 바꾼다. */
    private static int parseInt(@Nullable String value, String parameterName) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(VALIDATION_FAILED, "%s는 필수입니다.".formatted(parameterName));
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(VALIDATION_FAILED, "%s는 숫자여야 합니다.".formatted(parameterName));
        }
    }

    private static <T extends Enum<T>> @Nullable T parseEnum(@Nullable String value, Class<T> enumType,
                                                             String parameterName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(enumType, value.trim());
        } catch (IllegalArgumentException e) {
            String allowed = Arrays.stream(enumType.getEnumConstants())
                    .map(Enum::name)
                    .collect(Collectors.joining(", "));
            throw new BusinessException(VALIDATION_FAILED,
                    "%s는 %s 중 하나여야 합니다.".formatted(parameterName, allowed));
        }
    }
}
