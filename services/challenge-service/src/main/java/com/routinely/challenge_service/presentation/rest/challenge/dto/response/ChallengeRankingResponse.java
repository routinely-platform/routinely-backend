package com.routinely.challenge_service.presentation.rest.challenge.dto.response;

import com.routinely.challenge_service.application.dto.ChallengeRankingResult;
import com.routinely.challenge_service.application.dto.ChallengeRankingView;
import com.routinely.challenge_service.application.dto.UserProfile;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record ChallengeRankingResponse(
        List<RankEntryResponse> rankings,
        RankEntryResponse myRanking,
        long totalMembers
) {

    public record RankEntryResponse(
            int rank,
            Long userId,
            @Schema(description = "탈퇴했거나 이름을 가져오지 못했으면 null", nullable = true) String nickname,
            @Schema(description = "등록하지 않았거나 이름이 null인 경우 null", nullable = true) String profileImageUrl,
            @Schema(description = "탈퇴한 사용자. 이름을 가져오지 못한 경우는 false") boolean withdrawn,
            int acceptedCount,
            boolean isMe) {

        private static RankEntryResponse from(ChallengeRankingResult.Entry entry, UserProfile profile) {
            return new RankEntryResponse(
                    entry.rank(), entry.userId(), profile.nickname(), profile.profileImageUrl(), profile.withdrawn(),
                    entry.acceptedCount(), entry.isMe());
        }
    }

    public static ChallengeRankingResponse from(ChallengeRankingView view) {
        ChallengeRankingResult result = view.ranking();
        List<RankEntryResponse> rankings = result.rankings().stream()
                .map(entry -> RankEntryResponse.from(entry, view.profileOf(entry.userId())))
                .toList();
        RankEntryResponse myRanking = result.myRanking() != null
                ? RankEntryResponse.from(result.myRanking(), view.profileOf(result.myRanking().userId()))
                : null;
        return new ChallengeRankingResponse(rankings, myRanking, result.totalMembers());
    }
}
