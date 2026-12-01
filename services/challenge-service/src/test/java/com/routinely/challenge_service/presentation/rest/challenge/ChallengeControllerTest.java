package com.routinely.challenge_service.presentation.rest.challenge;

import org.springframework.mock.web.MockMultipartFile;
import java.io.IOException;
import com.routinely.challenge_service.application.ChallengeCreationService;
import com.routinely.challenge_service.application.ChallengeImageService;
import com.routinely.challenge_service.application.ChallengeRankingService;
import com.routinely.challenge_service.application.ChallengeService;
import com.routinely.challenge_service.domain.challenge.ChallengeSearchCondition;
import com.routinely.challenge_service.domain.challenge.MyChallengeSearchCondition;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@DisplayName("ChallengeController")
class ChallengeControllerTest {

    private final ChallengeService challengeService = mock(ChallengeService.class);
    private final ChallengeCreationService challengeCreationService = mock(ChallengeCreationService.class);
    private final ChallengeRankingService challengeRankingService = mock(ChallengeRankingService.class);
    private final ChallengeImageService challengeImageService = mock(ChallengeImageService.class);
    private final ChallengeController controller =
            new ChallengeController(challengeService, challengeCreationService, challengeRankingService, challengeImageService);

    @Test
    @DisplayName("공개챌린지목록조회_sort값이_잘못되면_검증예외를던진다")
    void getPublicChallenges_whenInvalidSort_throwsValidationException() {
        assertThatThrownBy(() -> controller.getPublicChallenges(
                100L,
                "0",
                "20",
                null,
                null,
                "UNKNOWN"
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
            assertThat(exception.getMessage()).isEqualTo("sort는 LATEST, IMMINENT, POPULAR 중 하나여야 합니다.");
        });

        verify(challengeService, never()).getPublicChallenges(any(), any(ChallengeSearchCondition.class), any());
    }

    @Test
    @DisplayName("내참여챌린지목록조회_status값이_잘못되면_검증예외를던진다")
    void getMyJoinedChallenges_whenInvalidStatus_throwsValidationException() {
        assertThatThrownBy(() -> controller.getMyJoinedChallenges(
                100L,
                "0",
                "20",
                null,
                null,
                "UNKNOWN",
                null
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
            assertThat(exception.getMessage()).isEqualTo("status는 WAITING, ACTIVE, ENDED 중 하나여야 합니다.");
        });

        verify(challengeService, never()).getMyJoinedChallenges(any(), any(MyChallengeSearchCondition.class), any());
    }

    @Test
    @DisplayName("챌린지목록조회_page값이_숫자가아니면_검증예외를던진다")
    void getPublicChallenges_whenPageIsNotNumber_throwsValidationException() {
        assertThatThrownBy(() -> controller.getPublicChallenges(
                100L,
                "abc",
                "20",
                null,
                null,
                null
        )).isInstanceOfSatisfying(BusinessException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
            assertThat(exception.getMessage()).isEqualTo("page는 숫자여야 합니다.");
        });

        verify(challengeService, never()).getPublicChallenges(any(), any(ChallengeSearchCondition.class), any());
    }

    @Test
    @DisplayName("대표이미지업로드_파일이없으면_EMPTY_FILE예외를던지고_서비스를호출하지않는다")
    void uploadChallengeImage_whenNoFile_throwsEmptyFile() {
        assertThatThrownBy(() -> controller.uploadChallengeImage(10L, 1L, null))
                .isInstanceOfSatisfying(BusinessException.class, exception ->
                        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.EMPTY_FILE));

        verify(challengeImageService, never()).upload(any());
    }

    @Test
    @DisplayName("대표이미지업로드_파일을읽지못하면_FILE_UPLOAD_FAILED와고정문구로던지고_원인을보존한다")
    void uploadChallengeImage_whenFileUnreadable_throwsFileUploadFailed() {
        IOException cause = new IOException("stream closed");

        assertThatThrownBy(() -> controller.uploadChallengeImage(1L, 10L, unreadableFile("image", cause)))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FILE_UPLOAD_FAILED))
                .hasMessage("파일을 읽는 중 오류가 발생했습니다.")
                .hasCauseReference(cause);
        verify(challengeImageService, never()).upload(any());
    }

    // getBytes()에서 IOException을 던지는 multipart — 비어 있지 않아야 빈 파일 검사를 지나 읽기 단계까지 간다
    private static MockMultipartFile unreadableFile(String name, IOException cause) {
        return new MockMultipartFile(name, "p.jpg", "image/jpeg", new byte[]{1, 2, 3}) {
            @Override
            public byte[] getBytes() throws IOException {
                throw cause;
            }
        };
    }
}
