package com.routinely.challenge_service.application;

import com.routinely.challenge_service.application.dto.ChallengeLeaveResult;
import com.routinely.challenge_service.infrastructure.redis.ChallengeRankingRedisRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 챌린지 탈퇴 유스케이스 (#159).
 *
 * <p>이 클래스에는 트랜잭션이 없다. 탈퇴 자체는 {@link ChallengeService#leaveChallenge}가 한 트랜잭션으로 하고,
 * 반환되면 커밋된 것이다. 하드 삭제였으면 그 뒤에 DB 밖 자원을 정리한다 — S3 대표 이미지와 Redis 랭킹 키.
 * 커밋 전에 지우면 롤백됐을 때 살아 있는 챌린지가 사라진 자원을 가리킨다. 커밋 뒤 정리가 실패하면
 * 아무도 읽지 않는 자원이 남을 뿐이라 경고만 남기고 탈퇴는 성공으로 응답한다.
 * 예외가 나면 정리하지 않는다 — 롤백됐거나 커밋 여부를 알 수 없다.
 *
 * <p>"반환되면 커밋된 것"은 바깥 트랜잭션이 없을 때만 참이다. 있으면 {@code leaveChallenge}가 거기에 합류해
 * 반환돼도 커밋 전이고, 그 뒤 바깥이 롤백되면 이미 지운 S3 · Redis는 돌아오지 않는다. 그래서 {@link #leave}는
 * {@link Propagation#NEVER}로 바깥 트랜잭션 안에서 부르는 것을 아무것도 바꾸기 전에 거절한다.
 */
@Slf4j
@Service
public class ChallengeLeaveService {

    private final ChallengeService challengeService;
    private final ChallengeImageService challengeImageService;
    private final ChallengeRankingRedisRepository rankingRedisRepository;

    public ChallengeLeaveService(ChallengeService challengeService,
                                 ChallengeImageService challengeImageService,
                                 ChallengeRankingRedisRepository rankingRedisRepository) {
        this.challengeService = challengeService;
        this.challengeImageService = challengeImageService;
        this.rankingRedisRepository = rankingRedisRepository;
    }

    @Transactional(propagation = Propagation.NEVER)
    public void leave(Long challengeId, Long userId, Long newLeaderUserId) {
        ChallengeLeaveResult result = challengeService.leaveChallenge(challengeId, userId, newLeaderUserId);
        if (!result.hardDeleted()) {
            return;
        }
        challengeImageService.deleteQuietly(result.imageObjectKey());
        deleteRankingQuietly(result.challengeId());
    }

    private void deleteRankingQuietly(Long challengeId) {
        try {
            rankingRedisRepository.deleteRanking(challengeId);
        } catch (RuntimeException e) {
            // 챌린지가 없어 랭킹 조회는 404가 먼저 나므로 남은 키는 읽히지 않는다.
            log.warn("삭제한 챌린지의 랭킹 키 정리 실패 (challengeId={}). 키가 남을 수 있습니다.", challengeId, e);
        }
    }
}
