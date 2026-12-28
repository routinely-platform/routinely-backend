package com.routinely.challenge_service.application.dto;

import java.util.Map;

/** 랭킹 계산 결과와, 거기 나온 사용자들의 이름. 맵에 없는 사용자는 이름을 가져오지 못한 것이다. */
public record ChallengeRankingView(ChallengeRankingResult ranking, Map<Long, UserProfile> profiles) {

    public UserProfile profileOf(Long userId) {
        return profiles.getOrDefault(userId, UserProfile.UNKNOWN);
    }
}
