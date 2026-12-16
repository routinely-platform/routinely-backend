package com.routinely.routine_service.application.challenge;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * challenge-service가 발행하는 {@code challenge.member.left} 이벤트 Payload. (event-spec.md §5, #158)
 *
 * <p>{@code challengeStatus}는 탈퇴 트랜잭션이 챌린지 행을 잠근 직후, 탈퇴 처리로 바뀌기 전의 상태다.
 * 이 서비스는 이 값으로 "시작 전 탈퇴인가"를 판정한다 — 챌린지 루틴은 {@code challenge.started}에서만 생기므로
 * {@code WAITING} 중의 탈퇴에는 끌 루틴이 없다.
 *
 * <p>{@code reason}은 쓰지 않는다(강퇴도 같은 동작 — v2). 계약을 그대로 옮겨 두기 위해 담는다.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ChallengeMemberLeftPayload(
        String eventId,
        String occurredAt,
        Long challengeId,
        Long userId,
        String reason,
        ChallengeStatus challengeStatus
) {

    /** 탈퇴 시점 챌린지 상태. 이 밖의 값은 리스너가 형식 오류로 격리한다. */
    public enum ChallengeStatus {
        WAITING, ACTIVE, ENDED
    }
}
