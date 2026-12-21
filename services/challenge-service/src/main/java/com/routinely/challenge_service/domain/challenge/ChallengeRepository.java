package com.routinely.challenge_service.domain.challenge;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ChallengeRepository extends JpaRepository<Challenge, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Challenge c WHERE c.id = :challengeId")
    Optional<Challenge> findByIdForUpdate(@Param("challengeId") Long challengeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Challenge c WHERE c.status = 'WAITING' AND c.startedAt <= :today")
    List<Challenge> findWaitingToActivate(@Param("today") LocalDate today);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Challenge c WHERE c.status = 'ACTIVE' AND c.endedAt < :today")
    List<Challenge> findActiveToEnd(@Param("today") LocalDate today);

    /** 하드 삭제의 마지막 단계. 자식(summary · members)을 먼저 지운 뒤 부른다. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM Challenge c WHERE c.id = :challengeId")
    int deleteByIdDirectly(@Param("challengeId") Long challengeId);
}
