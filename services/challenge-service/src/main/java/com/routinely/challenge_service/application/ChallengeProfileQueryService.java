package com.routinely.challenge_service.application;

import com.routinely.challenge_service.application.dto.ChallengeMemberResult;
import com.routinely.challenge_service.application.dto.ChallengeMembersView;
import com.routinely.challenge_service.application.dto.ChallengeRankingResult;
import com.routinely.challenge_service.application.dto.ChallengeRankingView;
import com.routinely.challenge_service.infrastructure.grpc.UserServiceGrpcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 랭킹 · 멤버 목록에 사용자 이름을 붙인다(#153).
 *
 * <p>DB 조회는 각 서비스의 읽기 트랜잭션에서 끝내고, 이름은 <b>트랜잭션 밖에서</b> user-service gRPC로 가져온다.
 * 원격 응답을 기다리는 동안 DB 커넥션을 쥐지 않기 위함이다. {@code NEVER}는 바깥에서 트랜잭션으로 감싸는 실수를 막는다.
 * 이름을 못 가져와도 본문은 그대로 나간다(fail-open).
 */
@Service
@Transactional(propagation = Propagation.NEVER)
public class ChallengeProfileQueryService {

    private final ChallengeRankingService challengeRankingService;
    private final ChallengeMembershipQueryService membershipQueryService;
    private final UserServiceGrpcClient userServiceGrpcClient;

    public ChallengeProfileQueryService(ChallengeRankingService challengeRankingService,
                                        ChallengeMembershipQueryService membershipQueryService,
                                        UserServiceGrpcClient userServiceGrpcClient) {
        this.challengeRankingService = challengeRankingService;
        this.membershipQueryService = membershipQueryService;
        this.userServiceGrpcClient = userServiceGrpcClient;
    }

    public ChallengeRankingView getRanking(Long challengeId, Long requestUserId, int limit) {
        ChallengeRankingResult ranking = challengeRankingService.getRanking(challengeId, requestUserId, limit);
        // 내 순위는 상위 목록 밖일 수 있어 함께 모은다
        Set<Long> userIds = Stream.concat(ranking.rankings().stream(), Stream.ofNullable(ranking.myRanking()))
                .map(ChallengeRankingResult.Entry::userId)
                .collect(Collectors.toSet());
        return new ChallengeRankingView(ranking, userServiceGrpcClient.getProfiles(userIds));
    }

    public ChallengeMembersView getMembers(Long challengeId, Long requestUserId) {
        List<ChallengeMemberResult> members = membershipQueryService.getActiveMembers(challengeId, requestUserId);
        Set<Long> userIds = members.stream().map(ChallengeMemberResult::userId).collect(Collectors.toSet());
        return new ChallengeMembersView(members, userServiceGrpcClient.getProfiles(userIds));
    }
}
