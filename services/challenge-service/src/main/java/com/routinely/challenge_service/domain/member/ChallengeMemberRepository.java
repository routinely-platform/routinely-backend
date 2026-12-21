package com.routinely.challenge_service.domain.member;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ChallengeMemberRepository extends JpaRepository<ChallengeMember, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM ChallengeMember m WHERE m.challenge.id = :challengeId AND m.userId = :userId")
    Optional<ChallengeMember> findLockedByChallengeIdAndUserId(
            @Param("challengeId") Long challengeId, @Param("userId") Long userId);

    List<ChallengeMember> findAllByChallengeIdAndStatusOrderByJoinedAtAscIdAsc(Long challengeId, MembershipStatus status);

    int countByChallengeIdAndStatus(Long challengeId, MembershipStatus status);

    @EntityGraph(attributePaths = "challenge")
    Page<ChallengeMember> findByUserIdAndStatus(Long userId, MembershipStatus status, Pageable pageable);

    Optional<ChallengeMember> findByChallengeIdAndUserIdAndStatus(
            Long challengeId,
            Long userId,
            MembershipStatus status
    );

    Optional<ChallengeMember> findByChallengeIdAndUserId(Long challengeId, Long userId);

    /** 자동 승계 후보. 동률은 id로 끊는다 — 시작 스냅샷과 같은 순서다. */
    Optional<ChallengeMember> findFirstByChallengeIdAndStatusAndRoleNotOrderByJoinedAtAscIdAsc(
            Long challengeId,
            MembershipStatus status,
            ChallengeMemberRole role
    );

    @Query("SELECT m.challenge.id AS challengeId, COUNT(m) AS count " +
            "FROM ChallengeMember m " +
            "WHERE m.challenge.id IN :challengeIds AND m.status = :status " +
            "GROUP BY m.challenge.id")
    List<MemberCountProjection> countMembersByChallengeIdsAndStatus(
            @Param("challengeIds") List<Long> challengeIds,
            @Param("status") MembershipStatus status);

    /**
     * 하드 삭제 전에 그 챌린지의 멤버 행을 상태와 무관하게(과거 LEFT 포함) 전부 잠근다.
     * 랭킹 처리기는 멤버 행을 잠근 채 summary를 INSERT하므로, 같은 행을 먼저 잡아 두어야
     * 삭제 도중 summary가 다시 생겨 challenges DELETE가 FK 위반으로 실패하지 않는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM ChallengeMember m WHERE m.challenge.id = :challengeId ORDER BY m.id")
    List<ChallengeMember> findAllLockedByChallengeId(@Param("challengeId") Long challengeId);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM ChallengeMember m WHERE m.challenge.id = :challengeId")
    int deleteAllByChallengeId(@Param("challengeId") Long challengeId);
}
