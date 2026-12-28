package com.routinely.challenge_service.presentation.rest.challenge.dto.response;

import com.routinely.challenge_service.application.dto.ChallengeMembersView;
import com.routinely.challenge_service.application.dto.UserProfile;
import com.routinely.challenge_service.domain.member.ChallengeMemberRole;
import com.routinely.challenge_service.domain.member.MembershipStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

public record ChallengeMemberListItemResponse(
        Long userId,
        @Schema(description = "탈퇴했거나 이름을 가져오지 못했으면 null", nullable = true) String nickname,
        @Schema(description = "등록하지 않았거나 이름이 null인 경우 null", nullable = true) String profileImageUrl,
        @Schema(description = "탈퇴한 사용자. 이름을 가져오지 못한 경우는 false") boolean withdrawn,
        ChallengeMemberRole role,
        @Schema(description = "멤버십 상태. 활성 멤버만 돌려주므로 항상 ACTIVE") MembershipStatus status,
        LocalDateTime joinedAt
) {

    public static List<ChallengeMemberListItemResponse> from(ChallengeMembersView view) {
        return view.members().stream()
                .map(member -> {
                    UserProfile profile = view.profileOf(member.userId());
                    return new ChallengeMemberListItemResponse(
                            member.userId(), profile.nickname(), profile.profileImageUrl(), profile.withdrawn(),
                            member.role(), member.status(), member.joinedAt());
                })
                .toList();
    }
}
