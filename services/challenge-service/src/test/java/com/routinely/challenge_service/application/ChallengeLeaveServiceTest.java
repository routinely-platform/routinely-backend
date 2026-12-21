package com.routinely.challenge_service.application;

import com.routinely.challenge_service.application.dto.ChallengeLeaveResult;
import com.routinely.challenge_service.infrastructure.redis.ChallengeRankingRedisRepository;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.storage.FileStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 탈퇴 뒤 외부 자원 정리 (#159) — 하드 삭제가 커밋된 뒤에만 S3 · Redis를 지우고, 그 실패는 탈퇴를 실패시키지 않는다. */
@DisplayName("ChallengeLeaveService")
class ChallengeLeaveServiceTest {

    private static final String IMAGE_KEY = "challenge-images/2026/12/a.jpg";

    private ChallengeService challengeService;
    private FileStorage fileStorage;
    private ChallengeRankingRedisRepository rankingRedisRepository;
    private ChallengeLeaveService leaveService;

    @BeforeEach
    void setUp() {
        challengeService = mock(ChallengeService.class);
        fileStorage = mock(FileStorage.class);
        rankingRedisRepository = mock(ChallengeRankingRedisRepository.class);
        ChallengeImageService imageService = new ChallengeImageService(mock(ChallengeImageWriter.class), fileStorage);
        leaveService = new ChallengeLeaveService(challengeService, imageService, rankingRedisRepository);
    }

    @Test
    @DisplayName("하드 삭제가 커밋되면(반환되면) 그 뒤에 이미지와 랭킹 키를 지운다")
    void hardDeleted_cleansUpAfterCommit() {
        when(challengeService.leaveChallenge(10L, 1L, null)).thenReturn(ChallengeLeaveResult.hardDeleted(10L, IMAGE_KEY));

        leaveService.leave(10L, 1L, null);

        InOrder order = inOrder(challengeService, fileStorage, rankingRedisRepository);
        order.verify(challengeService).leaveChallenge(10L, 1L, null);
        order.verify(fileStorage).delete(IMAGE_KEY);
        order.verify(rankingRedisRepository).deleteRanking(10L);
    }

    @Test
    @DisplayName("이미지가 없는 챌린지를 하드 삭제하면 랭킹 키만 지운다")
    void hardDeletedWithoutImage_onlyDeletesRanking() {
        when(challengeService.leaveChallenge(10L, 1L, null)).thenReturn(ChallengeLeaveResult.hardDeleted(10L, null));

        leaveService.leave(10L, 1L, null);

        verifyNoInteractions(fileStorage);
        verify(rankingRedisRepository).deleteRanking(10L);
    }

    @Test
    @DisplayName("하드 삭제가 아니면(승계 · 종료 · 일반 탈퇴) 아무것도 정리하지 않는다")
    void notHardDeleted_noCleanup() {
        when(challengeService.leaveChallenge(10L, 1L, 2L)).thenReturn(ChallengeLeaveResult.left(10L));

        leaveService.leave(10L, 1L, 2L);

        verifyNoInteractions(fileStorage, rankingRedisRepository);
    }

    @Test
    @DisplayName("탈퇴 트랜잭션이 예외로 끝나면(롤백) 이미지도 랭킹 키도 지우지 않는다")
    void transactionFailed_noCleanup() {
        when(challengeService.leaveChallenge(10L, 1L, null))
                .thenThrow(new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "롤백"));

        assertThatThrownBy(() -> leaveService.leave(10L, 1L, null)).isInstanceOf(BusinessException.class);

        verifyNoInteractions(fileStorage, rankingRedisRepository);
    }

    @Test
    @DisplayName("S3 삭제가 실패해도 경고만 남기고 랭킹 키는 지우며 탈퇴는 성공한다")
    void imageDeleteFails_stillSucceeds() {
        when(challengeService.leaveChallenge(10L, 1L, null)).thenReturn(ChallengeLeaveResult.hardDeleted(10L, IMAGE_KEY));
        doThrow(new RuntimeException("S3 down")).when(fileStorage).delete(any());

        assertThatCode(() -> leaveService.leave(10L, 1L, null)).doesNotThrowAnyException();

        verify(rankingRedisRepository).deleteRanking(10L);
    }

    @Test
    @DisplayName("Redis 삭제가 실패해도 경고만 남기고 탈퇴는 성공한다")
    void rankingDeleteFails_stillSucceeds() {
        when(challengeService.leaveChallenge(10L, 1L, null)).thenReturn(ChallengeLeaveResult.hardDeleted(10L, IMAGE_KEY));
        doThrow(new RuntimeException("Redis down")).when(rankingRedisRepository).deleteRanking(anyLong());

        assertThatCode(() -> leaveService.leave(10L, 1L, null)).doesNotThrowAnyException();

        verify(fileStorage).delete(IMAGE_KEY);
    }

    @Test
    @DisplayName("지목 값은 그대로 탈퇴 트랜잭션에 넘긴다")
    void designation_passedThrough() {
        when(challengeService.leaveChallenge(10L, 1L, 7L)).thenReturn(ChallengeLeaveResult.left(10L));

        leaveService.leave(10L, 1L, 7L);

        verify(challengeService).leaveChallenge(10L, 1L, 7L);
        verify(fileStorage, never()).delete(any());
    }
}
