package com.routinely.challenge_service.application.dto;

import java.util.List;
import java.util.Map;

/** 활성 멤버 목록과 그 사용자들의 이름. 맵에 없는 사용자는 이름을 가져오지 못한 것이다. */
public record ChallengeMembersView(List<ChallengeMemberResult> members, Map<Long, UserProfile> profiles) {

    public UserProfile profileOf(Long userId) {
        return profiles.getOrDefault(userId, UserProfile.UNKNOWN);
    }
}
