package com.routinely.challenge_service.application.dto;

/**
 * 탈퇴 트랜잭션의 결과. 하드 삭제였으면 커밋 뒤에 정리할 외부 자원(S3 이미지 · Redis 랭킹 키)을 알려 준다.
 *
 * @param hardDeleted    챌린지를 하드 삭제했는가 (WAITING · 방장 혼자)
 * @param challengeId    챌린지 ID — 하드 삭제면 Redis 키 정리에 쓴다
 * @param imageObjectKey 하드 삭제한 챌린지의 대표 이미지 키. 없거나 하드 삭제가 아니면 {@code null}
 */
public record ChallengeLeaveResult(boolean hardDeleted, Long challengeId, String imageObjectKey) {

    public static ChallengeLeaveResult left(Long challengeId) {
        return new ChallengeLeaveResult(false, challengeId, null);
    }

    public static ChallengeLeaveResult hardDeleted(Long challengeId, String imageObjectKey) {
        return new ChallengeLeaveResult(true, challengeId, imageObjectKey);
    }
}
