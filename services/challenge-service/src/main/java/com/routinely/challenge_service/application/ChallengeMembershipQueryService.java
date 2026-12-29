package com.routinely.challenge_service.application;

import static com.routinely.core.exception.ErrorCode.CHALLENGE_NOT_FOUND;
import static com.routinely.core.exception.ErrorCode.NOT_CHALLENGE_MEMBER;

import com.routinely.challenge_service.application.dto.ChallengeContextResult;
import com.routinely.challenge_service.application.dto.ChallengeMemberResult;
import com.routinely.challenge_service.application.dto.MembershipCheckResult;
import com.routinely.challenge_service.domain.challenge.Challenge;
import com.routinely.challenge_service.domain.challenge.ChallengeRepository;
import com.routinely.challenge_service.domain.member.ChallengeMemberRepository;
import com.routinely.challenge_service.domain.member.MembershipStatus;
import com.routinely.core.exception.BusinessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Transactional(readOnly = true)
public class ChallengeMembershipQueryService {

    private final ChallengeRepository challengeRepository;
    private final ChallengeMemberRepository challengeMemberRepository;

    public ChallengeMembershipQueryService(ChallengeRepository challengeRepository,
                                           ChallengeMemberRepository challengeMemberRepository) {
        this.challengeRepository = challengeRepository;
        this.challengeMemberRepository = challengeMemberRepository;
    }

    /**
     * chat-service의 채팅방 입장/메시지 발송 전 멤버 검증에 사용한다.
     * 비즈니스 판단(멤버 아님)은 예외가 아닌 응답 값으로 전달한다.
     */
    public MembershipCheckResult checkMembership(Long challengeId, Long userId) {
        return challengeMemberRepository
                .findByChallengeIdAndUserIdAndStatus(challengeId, userId, MembershipStatus.ACTIVE)
                .map(member -> MembershipCheckResult.activeMember(member.getRole()))
                .orElseGet(MembershipCheckResult::notMember);
    }

    /**
     * routine-service의 챌린지 루틴 실행 완료 처리 전 유효성 검증에 사용한다.
     */
    public ChallengeContextResult getChallengeContext(Long challengeId, Long userId) {
        Challenge challenge = challengeRepository.findById(challengeId)
                .orElseThrow(() -> new BusinessException(CHALLENGE_NOT_FOUND));

        boolean memberActive = challengeMemberRepository
                .findByChallengeIdAndUserIdAndStatus(challengeId, userId, MembershipStatus.ACTIVE)
                .isPresent();

        return new ChallengeContextResult(challenge.getStatus(), memberActive);
    }

    /**
     * 활성 멤버 목록을 참여순으로 돌려준다(#153). 챌린지 상태와 무관하게 활성 멤버만 볼 수 있다.
     * 순서가 자동 승계({@code joinedAt ASC, id ASC})와 같아, 방장을 뺀 첫 사람이 다음 승계 대상이다.
     */
    public List<ChallengeMemberResult> getActiveMembers(Long challengeId, Long requestUserId) {
        if (!challengeRepository.existsById(challengeId)) {
            throw new BusinessException(CHALLENGE_NOT_FOUND);
        }
        List<ChallengeMemberResult> members = challengeMemberRepository
                .findAllByChallengeIdAndStatusOrderByJoinedAtAscIdAsc(challengeId, MembershipStatus.ACTIVE).stream()
                .map(ChallengeMemberResult::from)
                .toList();
        if (members.stream().noneMatch(member -> member.userId().equals(requestUserId))) {
            throw new BusinessException(NOT_CHALLENGE_MEMBER);
        }
        return members;
    }
}
