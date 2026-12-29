package com.routinely.challenge_service.presentation.rest.challenge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.routinely.challenge_service.application.ChallengeCreationService;
import com.routinely.challenge_service.application.ChallengeImageService;
import com.routinely.challenge_service.application.ChallengeLeaveService;
import com.routinely.challenge_service.application.ChallengeProfileQueryService;
import com.routinely.challenge_service.application.ChallengeService;
import com.routinely.challenge_service.application.dto.ChallengeListResult;
import com.routinely.challenge_service.application.dto.ChallengeRankingResult;
import com.routinely.challenge_service.application.dto.ChallengeRankingView;
import com.routinely.challenge_service.domain.challenge.ChallengeLifecycleStatus;
import com.routinely.challenge_service.domain.challenge.ChallengeSearchCondition;
import com.routinely.challenge_service.domain.challenge.ChallengeSort;
import com.routinely.challenge_service.domain.challenge.MyChallengeSearchCondition;
import com.routinely.challenge_service.domain.challenge.MyChallengeSort;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.web.handler.GlobalExceptionHandler;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 챌린지 조회 API의 쿼리 파라미터 HTTP 계약(#225). 실패하면 첫 오류 하나가 최상위 {@code message}로 나가고 서비스는 호출되지 않는다.
 */
@WebMvcTest(controllers = ChallengeController.class)
@Import(GlobalExceptionHandler.class)
@DisplayName("챌린지 조회 쿼리 파라미터 (#225)")
class ChallengeQueryApiTest {

    private static final ChallengeListResult EMPTY_PAGE = new ChallengeListResult(List.of(), 0, 20, 0, 0);

    @Autowired MockMvc mvc;
    @MockitoBean ChallengeService challengeService;
    @MockitoBean ChallengeCreationService challengeCreationService;
    @MockitoBean ChallengeProfileQueryService challengeProfileQueryService;
    @MockitoBean ChallengeImageService challengeImageService;
    @MockitoBean ChallengeLeaveService challengeLeaveService;

    @BeforeEach
    void stubs() {
        when(challengeService.getPublicChallenges(any(), any(), any())).thenReturn(EMPTY_PAGE);
        when(challengeService.getMyJoinedChallenges(any(), any(), any())).thenReturn(EMPTY_PAGE);
        when(challengeProfileQueryService.getRanking(any(), any(), anyInt())).thenReturn(new ChallengeRankingView(new ChallengeRankingResult(
                List.of(), new ChallengeRankingResult.Entry(1, 100L, 0, true), 1), Map.of()));
    }

    private static MockHttpServletRequestBuilder list() {
        return get("/api/v1/challenges").header("X-User-Id", 100);
    }

    private static MockHttpServletRequestBuilder mine() {
        return get("/api/v1/challenges/me").header("X-User-Id", 100);
    }

    private static MockHttpServletRequestBuilder ranking() {
        return get("/api/v1/challenges/10/ranking").header("X-User-Id", 100);
    }

    private void expectRejected(MockHttpServletRequestBuilder request, String message) throws Exception {
        mvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(message))
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(challengeService, challengeProfileQueryService);
    }

    private ChallengeSearchCondition publicCondition() {
        ArgumentCaptor<ChallengeSearchCondition> cond = ArgumentCaptor.forClass(ChallengeSearchCondition.class);
        verify(challengeService).getPublicChallenges(eq(100L), cond.capture(), any());
        return cond.getValue();
    }

    private Pageable publicPageable() {
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(challengeService).getPublicChallenges(eq(100L), any(), pageable.capture());
        return pageable.getValue();
    }

    // ── 기존 단위 테스트에서 옮긴 것 ──

    @Test
    @DisplayName("공개 목록 sort가 허용값 밖이면 거부한다")
    void invalidSort_rejected() throws Exception {
        expectRejected(list().param("sort", "UNKNOWN"), "sort는 LATEST, IMMINENT, POPULAR 중 하나여야 합니다.");
    }

    @Test
    @DisplayName("내 챌린지 status가 허용값 밖이면 거부한다")
    void invalidStatus_rejected() throws Exception {
        expectRejected(mine().param("status", "UNKNOWN"), "status는 WAITING, ACTIVE, ENDED 중 하나여야 합니다.");
    }

    @Test
    @DisplayName("page가 숫자가 아니면 거부한다")
    void pageNotNumber_rejected() throws Exception {
        expectRejected(list().param("page", "abc"), "page는 숫자여야 합니다.");
    }

    // ── 회귀: 값 규칙 ──

    @Test
    @DisplayName("값을 변환해 서비스에 넘긴다")
    void values_delegated() throws Exception {
        mvc.perform(list().param("page", "2").param("size", "5").param("keyword", " 러닝 ")
                        .param("categoryCode", "A").param("sort", "POPULAR"))
                .andExpect(status().isOk());
        assertThat(publicPageable()).isEqualTo(PageRequest.of(2, 5));
        assertThat(publicCondition()).isEqualTo(new ChallengeSearchCondition("러닝", List.of("A"), ChallengeSort.POPULAR));
    }

    @Test
    @DisplayName("page · size가 없거나 빈 값이면 기본값 0 · 20이다")
    void emptyPaging_defaults() throws Exception {
        mvc.perform(list().param("page", "").param("size", "")).andExpect(status().isOk());
        assertThat(publicPageable()).isEqualTo(PageRequest.of(0, 20));
    }

    @Test
    @DisplayName("앞뒤 공백이 붙은 page는 받는다")
    void paddedPage_accepted() throws Exception {
        mvc.perform(list().param("page", " 2 ")).andExpect(status().isOk());
        assertThat(publicPageable()).isEqualTo(PageRequest.of(2, 20));
    }

    @ParameterizedTest(name = "{0}=\"{1}\" → {2}")
    @CsvSource(delimiter = '|', value = {
            "page|' '|page는 필수입니다.",
            "size|' '|size는 필수입니다.",
            "page|2147483648|page는 숫자여야 합니다.",
            "page|0x10|page는 숫자여야 합니다.",
            "page|-1|page는 0 이상이어야 합니다.",
            "size|0|size는 1 이상이어야 합니다."})
    @DisplayName("page · size의 공백 · 오버플로 · 16진수 · 범위 오류는 기존 문구로 거부한다")
    void invalidPaging_rejected(String name, String value, String message) throws Exception {
        expectRejected(list().param(name, value), message);
    }

    @Test
    @DisplayName("page와 size를 모두 숫자로 바꾼 뒤 범위를 본다 — page=-1&size=abc는 size 숫자 오류가 먼저다")
    void pagingErrorOrder_kept() throws Exception {
        expectRejected(list().param("page", "-1").param("size", "abc"), "size는 숫자여야 합니다.");
    }

    @Test
    @DisplayName("내 챌린지는 page · size를 status · sort보다 먼저 본다")
    void myChallengesErrorOrder_kept() throws Exception {
        expectRejected(mine().param("page", "-1").param("size", "abc").param("status", "DONE").param("sort", "WRONG"),
                "size는 숫자여야 합니다.");
        expectRejected(mine().param("status", "DONE").param("sort", "WRONG"),
                "status는 WAITING, ACTIVE, ENDED 중 하나여야 합니다.");
    }

    @Test
    @DisplayName("공백뿐인 sort · status는 값 없음으로 본다")
    void blankEnums_ignored() throws Exception {
        mvc.perform(mine().param("status", " ").param("sort", " ")).andExpect(status().isOk());
        ArgumentCaptor<MyChallengeSearchCondition> cond = ArgumentCaptor.forClass(MyChallengeSearchCondition.class);
        verify(challengeService).getMyJoinedChallenges(eq(100L), cond.capture(), any());
        assertThat(cond.getValue().status()).isNull();
        assertThat(cond.getValue().sort()).isEqualTo(MyChallengeSort.RECENT_JOIN);
    }

    // ── 회귀: @RequestParam이 읽는 입력 ──

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"categoryCode", "categoryCode[]"})
    @DisplayName("categoryCode 반복과 [] 반복은 두 원소다")
    void repeatedCategory_bound(String name) throws Exception {
        mvc.perform(list().param(name, "A", "B")).andExpect(status().isOk());
        assertThat(publicCondition().categoryCodes()).containsExactly("A", "B");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"categoryCode[0]", "categoryCode[256]"})
    @DisplayName("인덱스 형식 categoryCode는 무시한다")
    void indexedCategory_ignored(String name) throws Exception {
        mvc.perform(list().param(name, "A")).andExpect(status().isOk());
        assertThat(publicCondition().categoryCodes()).isEmpty();
    }

    @Test
    @DisplayName("헤더 · 접두사(!, _) 파라미터는 읽지 않는다")
    void headersAndPrefixes_ignored() throws Exception {
        mvc.perform(list().header("Page", "5").header("sort", "POPULAR").param("!page", "4").param("_size", "1"))
                .andExpect(status().isOk());
        assertThat(publicPageable()).isEqualTo(PageRequest.of(0, 20));
        assertThat(publicCondition().sort()).isEqualTo(ChallengeSort.LATEST);
    }

    @Test
    @DisplayName("내 챌린지도 헤더 · 접두사 · 인덱스 형식을 읽지 않는다")
    void myChallenges_headersPrefixesIndexes_ignored() throws Exception {
        mvc.perform(mine().header("Page", "5").header("status", "ENDED")
                        .param("!page", "4").param("_size", "1").param("categoryCode[256]", "A"))
                .andExpect(status().isOk());
        ArgumentCaptor<MyChallengeSearchCondition> cond = ArgumentCaptor.forClass(MyChallengeSearchCondition.class);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(challengeService).getMyJoinedChallenges(eq(100L), cond.capture(), pageable.capture());
        assertThat(pageable.getValue()).isEqualTo(PageRequest.of(0, 20));
        assertThat(cond.getValue().status()).isNull();
        assertThat(cond.getValue().categoryCodes()).isEmpty();
    }

    // ── 랭킹 ──

    @Test
    @DisplayName("랭킹 limit은 없거나 빈 값이면 3, 앞뒤 공백은 지운다")
    void rankingLimit_defaults() throws Exception {
        mvc.perform(ranking()).andExpect(status().isOk());
        mvc.perform(ranking().param("limit", "")).andExpect(status().isOk());
        verify(challengeProfileQueryService, org.mockito.Mockito.times(2)).getRanking(10L, 100L, 3);
        mvc.perform(ranking().param("limit", " 200 ")).andExpect(status().isOk());
        verify(challengeProfileQueryService).getRanking(10L, 100L, 200);
    }

    @ParameterizedTest(name = "limit=\"{0}\" → {1}")
    @CsvSource(delimiter = '|', value = {
            "0|limit은 1 이상이어야 합니다.",
            "201|limit은 200 이하여야 합니다.",
            "abc|limit는 숫자여야 합니다.",
            "2147483648|limit는 숫자여야 합니다.",
            "' '|limit는 필수입니다."})
    @DisplayName("랭킹 limit 범위 밖 · 형식 오류는 기존 문구로 거부한다")
    void invalidRankingLimit_rejected(String value, String message) throws Exception {
        expectRejected(ranking().param("limit", value), message);
    }

    @Test
    @DisplayName("랭킹도 헤더 · 접두사 · 인덱스 형식 파라미터를 읽지 않는다")
    void ranking_headersAndPrefixes_ignored() throws Exception {
        mvc.perform(ranking().header("Limit", "5").param("!limit", "4").param("_limit", "1").param("limit[0]", "5"))
                .andExpect(status().isOk());
        verify(challengeProfileQueryService).getRanking(10L, 100L, 3);
    }

    @Test
    @DisplayName("제어문자만 있는 limit(%00)은 필수 오류가 아니라 숫자 오류다")
    void controlCharacterLimit_rejectedAsFormat() throws Exception {
        expectRejected(ranking().param("limit", "\u0000"), "limit는 숫자여야 합니다.");
        expectRejected(ranking().param("limit", "\u0000\u3000"), "limit는 숫자여야 합니다.");
    }

    // ── 범위 밖: 서비스의 조회 규칙은 지금 응답 그대로 ──

    @Test
    @DisplayName("status=ENDED&sort=END_IMMINENT는 서비스가 거부하고 최상위 message 응답이 그대로다")
    void endedWithEndImminent_keepsServiceResponse() throws Exception {
        String message = "종료 임박순은 종료된 챌린지와 함께 조회할 수 없습니다.";
        when(challengeService.getMyJoinedChallenges(any(), any(), any()))
                .thenThrow(new BusinessException(ErrorCode.VALIDATION_FAILED, message));

        mvc.perform(mine().param("status", "ENDED").param("sort", "END_IMMINENT"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value(message))
                .andExpect(jsonPath("$.data").doesNotExist());
        ArgumentCaptor<MyChallengeSearchCondition> cond = ArgumentCaptor.forClass(MyChallengeSearchCondition.class);
        verify(challengeService).getMyJoinedChallenges(eq(100L), cond.capture(), any());
        assertThat(cond.getValue().status()).isEqualTo(ChallengeLifecycleStatus.ENDED);
        assertThat(cond.getValue().sort()).isEqualTo(MyChallengeSort.END_IMMINENT);
    }
}
