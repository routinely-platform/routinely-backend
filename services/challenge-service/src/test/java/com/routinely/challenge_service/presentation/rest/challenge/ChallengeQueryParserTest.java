package com.routinely.challenge_service.presentation.rest.challenge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.routinely.challenge_service.domain.challenge.ChallengeLifecycleStatus;
import com.routinely.challenge_service.domain.challenge.ChallengeSort;
import com.routinely.challenge_service.domain.challenge.MyChallengeSort;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.PageRequest;

@DisplayName("ChallengeQueryParser (#225)")
class ChallengeQueryParserTest {

    private static void assertRejected(Runnable call, String message) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .hasMessage(message)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("page · size를 Pageable로 바꾼다")
    void pageable_converts() {
        assertThat(ChallengeQueryParser.pageable(" 2 ", "5")).isEqualTo(PageRequest.of(2, 5));
    }

    @ParameterizedTest(name = "page={0} size={1} → {2}")
    @CsvSource(delimiter = '|', value = {
            "-1|abc|size는 숫자여야 합니다.",
            "-1|0|page는 0 이상이어야 합니다.",
            "0|0|size는 1 이상이어야 합니다.",
            "' '|20|page는 필수입니다.",
            "2147483648|20|page는 숫자여야 합니다.",
            "0x10|20|page는 숫자여야 합니다."})
    @DisplayName("둘 다 숫자로 바꾼 뒤 범위를 본다 — 첫 오류 하나")
    void pageable_firstError(String page, String size, String message) {
        assertRejected(() -> ChallengeQueryParser.pageable(page, size), message);
    }

    @Test
    @DisplayName("공개 목록 조건 — 빈 sort는 기본 정렬")
    void publicCondition_converts() {
        assertThat(ChallengeQueryParser.publicCondition("러닝", List.of("A"), "POPULAR").sort())
                .isEqualTo(ChallengeSort.POPULAR);
        assertThat(ChallengeQueryParser.publicCondition(null, null, " ").sort()).isEqualTo(ChallengeSort.LATEST);
        assertRejected(() -> ChallengeQueryParser.publicCondition(null, null, "popular"),
                "sort는 LATEST, IMMINENT, POPULAR 중 하나여야 합니다.");
    }

    @Test
    @DisplayName("내 목록 조건 — status를 sort보다 먼저 본다")
    void myCondition_converts() {
        var cond = ChallengeQueryParser.myCondition(null, null, " ENDED ", "END_IMMINENT");
        assertThat(cond.status()).isEqualTo(ChallengeLifecycleStatus.ENDED);
        assertThat(cond.sort()).isEqualTo(MyChallengeSort.END_IMMINENT);

        assertRejected(() -> ChallengeQueryParser.myCondition(null, null, "DONE", "WRONG"),
                "status는 WAITING, ACTIVE, ENDED 중 하나여야 합니다.");
    }

    @ParameterizedTest(name = "limit={0} → {1}")
    @CsvSource(delimiter = '|', value = {
            "0|limit은 1 이상이어야 합니다.",
            "201|limit은 200 이하여야 합니다.",
            "abc|limit는 숫자여야 합니다.",
            "' '|limit는 필수입니다."})
    @DisplayName("랭킹 limit은 1~200")
    void rankingLimit(String limit, String message) {
        assertThat(ChallengeQueryParser.rankingLimit(" 200 ")).isEqualTo(200);
        assertRejected(() -> ChallengeQueryParser.rankingLimit(limit), message);
    }
}
