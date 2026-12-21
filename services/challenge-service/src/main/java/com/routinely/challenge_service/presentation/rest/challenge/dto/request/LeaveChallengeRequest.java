package com.routinely.challenge_service.presentation.rest.challenge.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 챌린지 탈퇴 요청 본문. 본문 자체가 선택이다 — 없거나 {@code newLeaderUserId}가 null이면 자동 승계한다.
 *
 * @param newLeaderUserId 방장이 나가며 지목하는 다음 방장. 요청자가 방장이고, 대상이 자신이 아닌 활성 멤버여야 한다
 */
public record LeaveChallengeRequest(
        @Schema(description = "다음 방장으로 지목할 사용자 ID. 방장만 보낼 수 있고, 자신이 아닌 활성 멤버여야 한다. "
                + "없거나 null이면 가장 먼저 참여한 멤버가 승계한다.", example = "42", nullable = true)
        Long newLeaderUserId) {
}
