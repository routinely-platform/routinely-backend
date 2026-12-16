package com.routinely.challenge_service.application.event;

/**
 * 멤버 탈퇴 이벤트.
 *
 * @param challengeStatus 탈퇴 트랜잭션이 챌린지 행을 잠근 직후, 탈퇴 처리로 바뀌기 전의 상태
 *                        ({@code WAITING} · {@code ACTIVE} · {@code ENDED}). 혼자 남은 방장 탈퇴의
 *                        {@code end()}가 섞이지 않는다. routine-service는 이 값으로 "시작 전 탈퇴"를 판정한다.
 */
public record ChallengeMemberLeftEvent(
        String eventId,
        String occurredAt,
        Long challengeId,
        Long userId,
        String reason,
        String challengeStatus
) {}
