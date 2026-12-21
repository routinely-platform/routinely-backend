package com.routinely.challenge_service.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.challenge_service.application.dto.ChallengeLeaveResult;
import com.routinely.challenge_service.application.dto.ChallengeListResult;
import com.routinely.challenge_service.application.dto.ChallengeMemberResult;
import com.routinely.challenge_service.application.dto.ChallengeResult;
import com.routinely.challenge_service.application.dto.CreateChallengeCommand;
import com.routinely.challenge_service.application.dto.UpdateChallengeCommand;
import com.routinely.challenge_service.application.event.ChallengeMemberJoinedEvent;
import com.routinely.challenge_service.application.event.ChallengeMemberLeftEvent;
import com.routinely.challenge_service.domain.challenge.Challenge;
import com.routinely.challenge_service.domain.challenge.ChallengeLifecycleStatus;
import com.routinely.challenge_service.domain.challenge.ChallengePolicy;
import com.routinely.challenge_service.domain.challenge.ChallengeQueryRepository;
import com.routinely.challenge_service.domain.challenge.ChallengeRepository;
import com.routinely.challenge_service.domain.challenge.ChallengeSearchCondition;
import com.routinely.challenge_service.domain.challenge.MyChallengeSearchCondition;
import com.routinely.challenge_service.domain.member.ChallengeMember;
import com.routinely.challenge_service.domain.member.ChallengeMemberRepository;
import com.routinely.challenge_service.domain.member.ChallengeMemberRole;
import com.routinely.challenge_service.domain.member.MemberCountProjection;
import com.routinely.challenge_service.domain.member.MembershipStatus;
import com.routinely.challenge_service.domain.outbox.ChallengeOutbox;
import com.routinely.challenge_service.domain.outbox.ChallengeOutboxRepository;
import com.routinely.challenge_service.domain.summary.ChallengeMemberSummaryRepository;
import com.routinely.challenge_service.infrastructure.kafka.KafkaTopic;
import com.routinely.core.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.routinely.core.exception.ErrorCode.CHALLENGE_ALREADY_ACTIVE;
import static com.routinely.core.exception.ErrorCode.CHALLENGE_ALREADY_JOINED;
import static com.routinely.core.exception.ErrorCode.CHALLENGE_FULL;
import static com.routinely.core.exception.ErrorCode.CHALLENGE_MEMBER_EXPELLED;
import static com.routinely.core.exception.ErrorCode.CHALLENGE_NOT_FOUND;
import static com.routinely.core.exception.ErrorCode.FORBIDDEN;
import static com.routinely.core.exception.ErrorCode.INTERNAL_SERVER_ERROR;
import static com.routinely.core.exception.ErrorCode.NOT_CHALLENGE_MEMBER;
import static com.routinely.core.exception.ErrorCode.VALIDATION_FAILED;

@Slf4j
@Service
@Transactional(readOnly = true)
public class ChallengeService {

    private static final String AGGREGATE_TYPE = "challenge";

    private final ChallengeRepository challengeRepository;
    private final ChallengeQueryRepository challengeQueryRepository;
    private final ChallengeMemberRepository challengeMemberRepository;
    private final ChallengeOutboxRepository challengeOutboxRepository;
    private final ChallengeMemberSummaryRepository challengeMemberSummaryRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public ChallengeService(ChallengeRepository challengeRepository,
                            ChallengeQueryRepository challengeQueryRepository,
                            ChallengeMemberRepository challengeMemberRepository,
                            ChallengeOutboxRepository challengeOutboxRepository,
                            ChallengeMemberSummaryRepository challengeMemberSummaryRepository,
                            ObjectMapper objectMapper,
                            Clock clock) {
        this.challengeRepository = challengeRepository;
        this.challengeQueryRepository = challengeQueryRepository;
        this.challengeMemberRepository = challengeMemberRepository;
        this.challengeOutboxRepository = challengeOutboxRepository;
        this.challengeMemberSummaryRepository = challengeMemberSummaryRepository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional
    public ChallengeResult createChallengeAfterCategoryValidation(Long creatorUserId, CreateChallengeCommand command) {
        String inviteCode = command.isPublic() ? null : generateInviteCode();

        Challenge challenge = Challenge.create(command, creatorUserId, inviteCode);
        Challenge savedChallenge = challengeRepository.save(challenge);

        ChallengeMember leader = ChallengeMember.createLeader(savedChallenge, creatorUserId, now());
        challengeMemberRepository.save(leader);

        // 방장도 참여 이벤트를 낸다 — 일반 멤버와 같은 경로(Inbox → processMemberJoined)로 0회 랭킹 행이 생긴다. (#183)
        // 루틴 정의는 challenges에 저장하고 시작 시 challenge.started로 보낸다 — 생성 이벤트는 없다 (ADR-0044, #167).
        saveJoinedOutbox(savedChallenge, creatorUserId, ChallengeMemberRole.LEADER, toEventOccurredAt(now()));

        return ChallengeResult.from(
                savedChallenge,
                1,
                savedChallenge.getInviteCode(),
                ChallengeMemberRole.LEADER
        );
    }

    @Transactional
    public ChallengeResult updateChallenge(Long challengeId, Long requestUserId, UpdateChallengeCommand command) {
        // 멤버 수 · 상태 검사가 참여 · 시작 전이와 겹치지 않도록 챌린지 행을 잠근다.
        Challenge challenge = findChallengeByIdForUpdateOrThrow(challengeId);
        validateLeader(challengeId, requestUserId);

        boolean hasNonVisibilityChange = hasNonVisibilityFields(command);
        if (hasNonVisibilityChange) {
            validateChallengeIsWaiting(challenge);
        }

        int currentMemberCount = challengeMemberRepository
                .countByChallengeIdAndStatus(challengeId, MembershipStatus.ACTIVE);
        validateActiveMemberCount(currentMemberCount);

        if (command.isPublic() != null) {
            validateVisibilityUpdate(challenge, command.isPublic(), currentMemberCount);
        }

        if (hasNonVisibilityChange) {
            if (currentMemberCount == 1) {
                validateFreeNonVisibilityUpdate(challenge, command);
            } else {
                validateRestrictedNonVisibilityUpdate(challenge, command);
            }
        }

        if (command.isPublic() != null) {
            applyVisibilityUpdate(challenge, command.isPublic());
        }

        if (hasNonVisibilityChange) {
            applyNonVisibilityUpdate(challenge, command);
        }

        return ChallengeResult.from(
                challenge,
                currentMemberCount,
                challenge.isPublic() ? null : challenge.getInviteCode(),
                ChallengeMemberRole.LEADER
        );
    }

    public ChallengeListResult getMyJoinedChallenges(Long userId, MyChallengeSearchCondition cond, Pageable pageable) {
        validateMyChallengeSearchCondition(cond);
        Page<ChallengeMember> page = challengeQueryRepository.findMyJoinedChallenges(userId, cond, pageable);
        return buildJoinedChallengeListResult(page);
    }

    public ChallengeListResult getPublicChallenges(Long userId, ChallengeSearchCondition cond, Pageable pageable) {
        Page<Challenge> page = challengeQueryRepository.findPublicChallenges(userId, cond, pageable);
        return buildChallengeListResult(page);
    }

    public ChallengeResult getChallengeDetail(Long challengeId, Long requestUserId) {
        Challenge challenge = findChallengeByIdOrThrow(challengeId);
        ChallengeMember activeMember = findActiveMembership(challengeId, requestUserId)
                .orElseThrow(() -> new BusinessException(NOT_CHALLENGE_MEMBER));
        int memberCount = challengeMemberRepository
                .countByChallengeIdAndStatus(challengeId, MembershipStatus.ACTIVE);

        // TODO: routine_template, routines, routine_executions, challenge_member_summary, feed, member 정보 조회 필
        // routine-service(routine_template, routines, routine_executions, feeds)에는 grpc 통신, member-srevice(member)에도 grpc 통신 (공통)
        // CompletableFuture로 병렬 처리
        // 리더인 경우에만 챌린지 참여자 목록 조회할지 고려 필요

        return ChallengeResult.from(
                challenge,
                memberCount,
                resolveVisibleInviteCode(challenge, activeMember),
                activeMember.getRole()
        );
    }

    @Transactional
    public ChallengeMemberResult joinChallenge(Long challengeId, Long userId) {
        Challenge challenge = findChallengeByIdForUpdateOrThrow(challengeId);

        if (!challenge.isPublic()) {
            throw new BusinessException(FORBIDDEN, "공개 챌린지에만 참여할 수 있습니다.");
        }
        if (challenge.getStatus() != ChallengeLifecycleStatus.WAITING) {
            throw new BusinessException(CHALLENGE_ALREADY_ACTIVE);
        }

        Optional<ChallengeMember> existingMember =
                challengeMemberRepository.findByChallengeIdAndUserId(challengeId, userId);

        if (existingMember.isPresent()) {
            ChallengeMember member = existingMember.get();
            if (member.isActive()) {
                throw new BusinessException(CHALLENGE_ALREADY_JOINED);
            }
            if (member.isExpelled()) {
                throw new BusinessException(CHALLENGE_MEMBER_EXPELLED);
            }

            validateCapacity(challengeId, challenge.getMaxMembers());
            LocalDateTime joinedAt = now();
            member.rejoin(joinedAt);
            saveJoinedOutbox(challenge, userId, member.getRole(), toEventOccurredAt(joinedAt));
            return ChallengeMemberResult.from(member);
        }

        validateCapacity(challengeId, challenge.getMaxMembers());
        LocalDateTime joinedAt = now();
        ChallengeMember member = ChallengeMember.createMember(challenge, userId, joinedAt);
        ChallengeMember savedMember = challengeMemberRepository.save(member);
        saveJoinedOutbox(challenge, userId, savedMember.getRole(), toEventOccurredAt(joinedAt));
        return ChallengeMemberResult.from(savedMember);
    }

    /**
     * 챌린지 탈퇴. 방장이면 "탈퇴 직전 상태 × 탈퇴 직전 활성 인원(방장 포함)"으로 갈린다 (#159).
     *
     * <ul>
     *   <li>{@code WAITING} + 1명 → 하드 삭제. summary → members → challenges를 지우고 이벤트를 내지 않는다</li>
     *   <li>{@code ACTIVE}·{@code ENDED} + 1명 → {@code end()} (현행)</li>
     *   <li>2명 이상 → 지목한 멤버, 없으면 {@code joinedAt, id}가 가장 이른 멤버에게 승계</li>
     * </ul>
     *
     * <p>지목 검증은 모든 변경보다 먼저 한다 — 실패하면 역할 · 멤버십 · Outbox가 그대로다.
     * 반환되면 커밋된 것이다. 하드 삭제의 외부 자원(S3 · Redis)은 호출자가 커밋 뒤에 정리한다.
     *
     * @param newLeaderUserId 방장이 지목한 다음 방장. {@code null}이면 자동 승계
     */
    @Transactional
    public ChallengeLeaveResult leaveChallenge(Long challengeId, Long userId, Long newLeaderUserId) {
        // 참여 · 시작 전이 · 이미지 변경과 겹치지 않도록 챌린지 행을 잠근다.
        Challenge challenge = findChallengeByIdForUpdateOrThrow(challengeId);
        // 혼자 남은 방장 탈퇴의 end()보다 먼저 읽는다 — 소비자가 보는 것은 "탈퇴 시점의 단계"다.
        ChallengeLifecycleStatus statusAtLeave = challenge.getStatus();

        ChallengeMember member = findActiveMembership(challengeId, userId)
                .orElseThrow(() -> new BusinessException(NOT_CHALLENGE_MEMBER));
        boolean isLeader = member.getRole() == ChallengeMemberRole.LEADER;
        Optional<ChallengeMember> designated = validateDesignatedLeader(challengeId, userId, isLeader, newLeaderUserId);

        if (!isLeader) {
            leaveAndSaveOutbox(challenge, member, statusAtLeave, null);
            return ChallengeLeaveResult.left(challengeId);
        }

        int activeCount = challengeMemberRepository.countByChallengeIdAndStatus(challengeId, MembershipStatus.ACTIVE);
        if (activeCount == 1) {
            if (statusAtLeave == ChallengeLifecycleStatus.WAITING) {
                return hardDelete(challenge);
            }
            challenge.end();
            leaveAndSaveOutbox(challenge, member, statusAtLeave, null);
            return ChallengeLeaveResult.left(challengeId);
        }

        ChallengeMember nextLeader = designated.orElseGet(() -> challengeMemberRepository
                .findFirstByChallengeIdAndStatusAndRoleNotOrderByJoinedAtAscIdAsc(
                        challengeId, MembershipStatus.ACTIVE, ChallengeMemberRole.LEADER)
                .orElseThrow(() -> new BusinessException(INTERNAL_SERVER_ERROR,
                        "활성 멤버가 둘 이상인데 승계 후보가 없습니다. challengeId=" + challengeId)));
        nextLeader.promoteToLeader();
        member.demoteToMember();
        leaveAndSaveOutbox(challenge, member, statusAtLeave, nextLeader.getUserId());
        return ChallengeLeaveResult.left(challengeId);
    }

    /**
     * 지목 규칙(#159 결정 3-A) — 값이 있으면 요청자가 방장이고, 대상이 자신이 아닌 활성 멤버여야 한다.
     * 혼자 남은 방장이 지목하면 대상이 될 활성 멤버가 없으므로 여기서 걸린다.
     */
    private Optional<ChallengeMember> validateDesignatedLeader(Long challengeId, Long userId,
                                                              boolean isLeader, Long newLeaderUserId) {
        if (newLeaderUserId == null) {
            return Optional.empty();
        }
        if (!isLeader) {
            throw new BusinessException(VALIDATION_FAILED, "방장만 다음 방장을 지목할 수 있습니다.");
        }
        if (newLeaderUserId.equals(userId)) {
            throw new BusinessException(VALIDATION_FAILED, "자기 자신을 다음 방장으로 지목할 수 없습니다.");
        }
        return Optional.of(findActiveMembership(challengeId, newLeaderUserId)
                .orElseThrow(() -> new BusinessException(VALIDATION_FAILED,
                        "다음 방장은 이 챌린지의 다른 활성 멤버여야 합니다.")));
    }

    /**
     * 시작 전 · 방장 혼자인 챌린지를 지운다. 자식부터 지워야 FK에 걸리지 않는다.
     *
     * <p>멤버 행을 먼저 전부 잠근다 — 랭킹 처리기는 챌린지 행이 아니라 멤버 행을 잠근 채 summary를 INSERT한다.
     * 잠그지 않으면 summary를 지운 뒤 처리기가 summary를 다시 넣고 커밋해 challenges DELETE가 FK 위반으로 실패한다.
     * 처리기가 먼저 잡았으면 그 커밋을 기다린 뒤 지우므로 방금 생긴 summary까지 함께 지워진다.
     */
    private ChallengeLeaveResult hardDelete(Challenge challenge) {
        Long challengeId = challenge.getId();
        String imageObjectKey = challenge.getImageObjectKey();

        // 결과는 쓰지 않는다 — SELECT ... FOR UPDATE로 멤버 행을 잠그는 것이 목적이다. 지우지 말 것.
        // 랭킹 처리기는 summary를 쓰기 전에 항상 멤버 행부터 잠근다(lockMemberUnlessChallengeDeleted).
        // 같은 행을 summary 삭제보다 먼저 잡아야 처리기가 그사이 summary를 넣지 못한다. 빼면 마지막 DELETE가
        // fk_cms_challenge 위반으로 실패한다 — ChallengeLeaveConcurrencyTest.processorHoldsMemberLockFirst_*
        challengeMemberRepository.findAllLockedByChallengeId(challengeId);
        challengeMemberSummaryRepository.deleteAllByChallengeId(challengeId);
        challengeMemberRepository.deleteAllByChallengeId(challengeId);
        challengeRepository.deleteByIdDirectly(challengeId);

        log.info("시작 전 빈 챌린지를 삭제했습니다. challengeId={}", challengeId);
        return ChallengeLeaveResult.hardDeleted(challengeId, imageObjectKey);
    }

    private void leaveAndSaveOutbox(Challenge challenge, ChallengeMember member,
                                    ChallengeLifecycleStatus statusAtLeave, Long newLeaderUserId) {
        LocalDateTime leftAt = now();
        member.leave(leftAt);
        saveLeftOutbox(challenge, member.getUserId(), "LEFT", statusAtLeave, newLeaderUserId,
                toEventOccurredAt(leftAt));
    }

    // TODO: v2 - joinByInviteCode(String inviteCode, Long userId): 초대 코드로 비공개 챌린지 참여

    private void validateCapacity(Long challengeId, int maxMembers) {
        int activeCount = challengeMemberRepository.countByChallengeIdAndStatus(challengeId, MembershipStatus.ACTIVE);
        if (activeCount >= maxMembers) {
            throw new BusinessException(CHALLENGE_FULL);
        }
    }

    private void validateMyChallengeSearchCondition(MyChallengeSearchCondition cond) {
        if (cond.hasEndedStatusWithEndImminentSort()) {
            throw new BusinessException(VALIDATION_FAILED, "종료 임박순은 종료된 챌린지와 함께 조회할 수 없습니다.");
        }
    }

    private void saveJoinedOutbox(Challenge challenge, Long userId, ChallengeMemberRole role, String occurredAt) {
        ChallengeMemberJoinedEvent event = new ChallengeMemberJoinedEvent(
                UUID.randomUUID().toString(),
                occurredAt,
                challenge.getId(),
                challenge.getTitle(),
                userId,
                role.name()
        );
        String payload = serializeEvent(event);
        String idempotencyKey = KafkaTopic.CHALLENGE_MEMBER_JOINED + ":" + challenge.getId() + ":" + userId + ":" + occurredAt;
        challengeOutboxRepository.save(
                ChallengeOutbox.create(AGGREGATE_TYPE, challenge.getId(), KafkaTopic.CHALLENGE_MEMBER_JOINED, payload, idempotencyKey, now())
        );
    }

    private void saveLeftOutbox(Challenge challenge, Long userId, String reason,
                                ChallengeLifecycleStatus statusAtLeave, Long newLeaderUserId, String occurredAt) {
        Long challengeId = challenge.getId();
        ChallengeMemberLeftEvent event = new ChallengeMemberLeftEvent(
                UUID.randomUUID().toString(),
                occurredAt,
                challengeId,
                userId,
                reason,
                statusAtLeave.name(),
                newLeaderUserId,
                challenge.getTitle()
        );
        String payload = serializeEvent(event);
        String idempotencyKey = KafkaTopic.CHALLENGE_MEMBER_LEFT + ":" + challengeId + ":" + userId + ":" + occurredAt;
        challengeOutboxRepository.save(
                ChallengeOutbox.create(AGGREGATE_TYPE, challengeId, KafkaTopic.CHALLENGE_MEMBER_LEFT, payload, idempotencyKey, now())
        );
    }

    private String serializeEvent(Object event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new BusinessException(INTERNAL_SERVER_ERROR, "이벤트 직렬화에 실패했습니다.");
        }
    }

    private String generateInviteCode() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    private Challenge findChallengeByIdOrThrow(Long challengeId) {
        return challengeRepository.findById(challengeId)
                .orElseThrow(() -> new BusinessException(CHALLENGE_NOT_FOUND));
    }

    private Challenge findChallengeByIdForUpdateOrThrow(Long challengeId) {
        return challengeRepository.findByIdForUpdate(challengeId)
                .orElseThrow(() -> new BusinessException(CHALLENGE_NOT_FOUND));
    }

    private Optional<ChallengeMember> findActiveMembership(Long challengeId, Long userId) {
        return challengeMemberRepository.findByChallengeIdAndUserIdAndStatus(
                challengeId,
                userId,
                MembershipStatus.ACTIVE
        );
    }

    private void validateLeader(Long challengeId, Long requestUserId) {
        ChallengeMember member = findActiveMembership(challengeId, requestUserId)
                .orElseThrow(() -> new BusinessException(NOT_CHALLENGE_MEMBER));

        if (member.getRole() != ChallengeMemberRole.LEADER) {
            throw new BusinessException(FORBIDDEN, "챌린지 방장만 수정할 수 있습니다.");
        }
    }

    private void validateChallengeIsWaiting(Challenge challenge) {
        if (challenge.getStatus() != ChallengeLifecycleStatus.WAITING) {
            throw new BusinessException(VALIDATION_FAILED, "대기 중인 챌린지만 수정할 수 있습니다.");
        }
    }

    private boolean hasNonVisibilityFields(UpdateChallengeCommand command) {
        return command.title() != null
                || command.description() != null
                || command.maxMembers() != null
                || command.startedAt() != null
                || command.endedAt() != null
                || command.routineTitle() != null;
    }

    private void validateActiveMemberCount(int memberCount) {
        if (memberCount < 1) {
            throw new BusinessException(INTERNAL_SERVER_ERROR, "챌린지 멤버 상태가 올바르지 않습니다.");
        }
    }

    private void validateVisibilityUpdate(Challenge challenge, boolean requestedIsPublic, int memberCount) {
        if (challenge.getStatus() == ChallengeLifecycleStatus.ENDED) {
            throw new BusinessException(VALIDATION_FAILED, "종료된 챌린지는 공개 여부를 수정할 수 없습니다.");
        }

        if (challenge.isPublic() == requestedIsPublic) {
            return;
        }

        if (challenge.isPublic() && !requestedIsPublic && memberCount > 1) {
            throw new BusinessException(VALIDATION_FAILED, "멤버가 존재하는 챌린지는 공개 → 비공개 변경이 불가능합니다.");
        }
    }

    private void applyVisibilityUpdate(Challenge challenge, boolean requestedIsPublic) {
        if (challenge.isPublic() == requestedIsPublic) {
            return;
        }

        if (requestedIsPublic) {
            challenge.makePublic();
        } else {
            String inviteCode = challenge.getInviteCode() != null ? challenge.getInviteCode() : generateInviteCode();
            challenge.makePrivate(inviteCode);
        }
    }

    private void validateFreeNonVisibilityUpdate(Challenge challenge, UpdateChallengeCommand command) {
        if (command.startedAt() != null && command.startedAt().isBefore(LocalDate.now(clock))) {
            throw new BusinessException(VALIDATION_FAILED, "시작일은 오늘 이후여야 합니다.");
        }
        LocalDate targetStartedAt = command.startedAt() != null ? command.startedAt() : challenge.getStartedAt();
        LocalDate targetEndedAt = command.endedAt() != null ? command.endedAt() : challenge.getEndedAt();
        validateScheduleChange(targetStartedAt, targetEndedAt);
    }

    private void validateRestrictedNonVisibilityUpdate(Challenge challenge, UpdateChallengeCommand command) {
        if (command.title() != null) {
            throw new BusinessException(VALIDATION_FAILED, "다른 멤버가 있어 제목을 변경할 수 없습니다.");
        }
        if (command.routineTitle() != null) {
            // 참여 결정의 근거라 다른 멤버가 동의한 뒤에는 바꾸지 않는다 (ADR-0044)
            throw new BusinessException(VALIDATION_FAILED, "다른 멤버가 있어 루틴 제목을 변경할 수 없습니다.");
        }
        if (command.startedAt() != null) {
            throw new BusinessException(VALIDATION_FAILED, "다른 멤버가 있어 시작일을 변경할 수 없습니다.");
        }
        if (command.endedAt() != null) {
            throw new BusinessException(VALIDATION_FAILED, "다른 멤버가 있어 종료일을 변경할 수 없습니다.");
        }
        if (command.maxMembers() != null && command.maxMembers() < challenge.getMaxMembers()) {
            throw new BusinessException(VALIDATION_FAILED, "다른 멤버가 있어 최대 인원을 줄일 수 없습니다.");
        }
    }

    private void applyNonVisibilityUpdate(Challenge challenge, UpdateChallengeCommand command) {
        if (command.title() != null) {
            challenge.updateTitle(command.title());
        }
        if (command.description() != null) {
            challenge.updateDescription(command.description());
        }
        if (command.maxMembers() != null) {
            challenge.updateMaxMembers(command.maxMembers());
        }
        if (command.startedAt() != null) {
            challenge.updateStartedAt(command.startedAt());
        }
        if (command.endedAt() != null) {
            challenge.updateEndedAt(command.endedAt());
        }
        if (command.routineTitle() != null) {
            challenge.changeRoutineTitle(command.routineTitle());
        }
    }

    private void validateScheduleChange(LocalDate targetStartedAt, LocalDate targetEndedAt) {
        if (targetEndedAt.isBefore(targetStartedAt)) {
            throw new BusinessException(VALIDATION_FAILED, "종료일은 시작일보다 빠를 수 없습니다.");
        }
        if (!ChallengePolicy.isPeriodWithinLimit(targetStartedAt, targetEndedAt)) {
            throw new BusinessException(VALIDATION_FAILED, ChallengePolicy.MAX_PERIOD_MESSAGE);
        }
    }

    private ChallengeListResult buildChallengeListResult(Page<Challenge> page) {
        Map<Long, Integer> memberCounts = countActiveMembersByChallengeIds(
                page.getContent().stream()
                        .map(Challenge::getId)
                        .toList()
        );

        return ChallengeListResult.from(page, memberCounts);
    }

    private ChallengeListResult buildJoinedChallengeListResult(Page<ChallengeMember> page) {
        Map<Long, Integer> memberCounts = countActiveMembersByChallengeIds(
                page.getContent().stream()
                        .map(member -> member.getChallenge().getId())
                        .toList()
        );

        return ChallengeListResult.fromMemberships(page, memberCounts);
    }

    private Map<Long, Integer> countActiveMembersByChallengeIds(List<Long> challengeIds) {
        if (challengeIds.isEmpty()) {
            return Map.of();
        }

        return challengeMemberRepository
                .countMembersByChallengeIdsAndStatus(challengeIds, MembershipStatus.ACTIVE)
                .stream()
                .collect(Collectors.toMap(
                        MemberCountProjection::getChallengeId,
                        p -> p.getCount().intValue()));
    }

    private String resolveVisibleInviteCode(Challenge challenge, ChallengeMember activeMember) {
        if (challenge.isPublic()) {
            return null;
        }

        return activeMember.getRole() == ChallengeMemberRole.LEADER ? challenge.getInviteCode() : null;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private String toEventOccurredAt(LocalDateTime dateTime) {
        return dateTime.atZone(clock.getZone()).toInstant().toString();
    }
}
