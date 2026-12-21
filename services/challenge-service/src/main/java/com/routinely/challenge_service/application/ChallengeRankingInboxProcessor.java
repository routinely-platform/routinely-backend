package com.routinely.challenge_service.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.challenge_service.application.event.ChallengeMemberJoinedEvent;
import com.routinely.challenge_service.application.event.ChallengeMemberLeftEvent;
import com.routinely.challenge_service.application.routine.RoutineExecutionCompletedPayload;
import com.routinely.challenge_service.domain.challenge.ChallengeRepository;
import com.routinely.challenge_service.domain.inbox.ChallengeInbox;
import com.routinely.challenge_service.domain.inbox.ChallengeInboxRepository;
import com.routinely.challenge_service.domain.inbox.InboxStatus;
import com.routinely.challenge_service.domain.member.ChallengeMember;
import com.routinely.challenge_service.domain.member.ChallengeMemberRepository;
import com.routinely.challenge_service.domain.member.MembershipStatus;
import com.routinely.challenge_service.domain.summary.ChallengeMemberSummary;
import com.routinely.challenge_service.domain.summary.ChallengeMemberSummaryRepository;
import com.routinely.challenge_service.infrastructure.kafka.KafkaTopic;
import com.routinely.challenge_service.infrastructure.redis.ChallengeRankingRedisRepository;
import com.routinely.core.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

import static com.routinely.core.exception.ErrorCode.INTERNAL_SERVER_ERROR;

/**
 * challenge_inbox의 RECEIVED 건을 event_type별로 처리해 랭킹 집계를 갱신한다. (#48, ADR-0028)
 *
 * <p>각 메시지는 독립 트랜잭션으로 처리된다. summary(DB) 갱신과 ZSET(Redis) 갱신을 한 메서드에서 수행하되
 * ZSET 갱신을 마지막에 두어, ZSET 실패 시 트랜잭션이 롤백되고 Inbox가 RECEIVED로 남아 재시도된다.
 * ZSET 갱신은 절대값(ZADD)이라 재시도로 같은 값을 덮어써도 멱등하다.
 */
@Slf4j
@Service
public class ChallengeRankingInboxProcessor {

    static final int MAX_RETRY = 5;
    private static final int MAX_ERROR_LENGTH = 1000;

    private final ChallengeInboxRepository inboxRepository;
    private final ChallengeMemberSummaryRepository summaryRepository;
    private final ChallengeRankingRedisRepository rankingRedisRepository;
    private final ChallengeMemberRepository memberRepository;
    private final ChallengeRepository challengeRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public ChallengeRankingInboxProcessor(ChallengeInboxRepository inboxRepository,
                                          ChallengeMemberSummaryRepository summaryRepository,
                                          ChallengeRankingRedisRepository rankingRedisRepository,
                                          ChallengeMemberRepository memberRepository,
                                          ChallengeRepository challengeRepository,
                                          ObjectMapper objectMapper,
                                          Clock clock) {
        this.inboxRepository = inboxRepository;
        this.summaryRepository = summaryRepository;
        this.rankingRedisRepository = rankingRedisRepository;
        this.memberRepository = memberRepository;
        this.challengeRepository = challengeRepository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional
    public void processInbox(Long inboxId) {
        ChallengeInbox inbox = inboxRepository.findById(inboxId)
                .orElseThrow(() -> new BusinessException(INTERNAL_SERVER_ERROR,
                        "처리할 Inbox 메시지를 찾을 수 없습니다. id=" + inboxId));

        // 다른 인스턴스/이전 폴링이 이미 처리한 경우 재처리하지 않는다.
        if (inbox.getStatus() != InboxStatus.RECEIVED) {
            return;
        }

        switch (inbox.getEventType()) {
            case KafkaTopic.CHALLENGE_MEMBER_JOINED -> processMemberJoined(inbox.getPayload());
            case KafkaTopic.CHALLENGE_MEMBER_LEFT -> processMemberLeft(inbox.getPayload());
            case KafkaTopic.ROUTINE_EXECUTION_COMPLETED, KafkaTopic.ROUTINE_EXECUTION_CANCELLED ->
                    processExecutionSnapshot(inbox.getEventType(), inbox.getPayload());
            // 구독한 토픽만 Inbox에 들어온다. 모르는 eventType은 배선 오류라 PROCESSED로 삼키지 않고 실패로 남긴다(#158).
            default -> throw new BusinessException(INTERNAL_SERVER_ERROR,
                    "처리 대상이 아닌 eventType입니다. id=%d, eventType=%s".formatted(inboxId, inbox.getEventType()));
        }

        inbox.markProcessed(LocalDateTime.now(clock));
    }

    @Transactional
    public void recordFailure(Long inboxId, String errorMessage) {
        inboxRepository.findById(inboxId).ifPresent(inbox ->
                inbox.recordFailure(MAX_RETRY, truncate(errorMessage)));
    }

    /**
     * 멤버 참여 — 0회 랭킹 행을 생성한다. 이미 집계 행이 있으면(완료 이벤트가 먼저 처리됐거나 재참여) 점수를 0으로
     * 되돌리지 않고, 멤버가 지금 {@code ACTIVE}면 <b>기존 점수로 ZSET에 다시 넣는다</b>(#158 재참여 복원).
     *
     * <p>순서와 무관하게 수렴한다 — 멤버 행을 잠그고 DB의 현재 상태로 판단하므로, 재참여 {@code joined}가 앞선
     * {@code left}보다 먼저 처리돼도 {@code left}가 ZREM을 건너뛰어 결과가 같다.
     */
    private void processMemberJoined(String payloadJson) {
        ChallengeMemberJoinedEvent event = deserialize(payloadJson, ChallengeMemberJoinedEvent.class,
                KafkaTopic.CHALLENGE_MEMBER_JOINED);

        Optional<ChallengeMember> locked = lockMemberUnlessChallengeDeleted(
                KafkaTopic.CHALLENGE_MEMBER_JOINED, event.challengeId(), event.userId());
        if (locked.isEmpty()) return;
        ChallengeMember member = locked.get();
        var existing = summaryRepository.findByChallengeIdAndUserId(event.challengeId(), event.userId());
        if (existing.isPresent()) {
            if (member.getStatus() == MembershipStatus.ACTIVE) {
                rankingRedisRepository.updateScore(event.challengeId(), event.userId(),
                        existing.get().getAcceptedCount());
            }
            return;
        }

        ChallengeMemberSummary summary = ChallengeMemberSummary.create(event.challengeId(), event.userId());
        summaryRepository.save(summary);
        if (member.getStatus() == MembershipStatus.ACTIVE) {
            rankingRedisRepository.updateScore(event.challengeId(), event.userId(), 0);
        }
    }

    /**
     * 멤버 탈퇴 — ZSET에서 뺀다(ZREM). summary 행은 재참여 복원을 위해 남긴다.
     *
     * <p>멤버 버전 없이 순서 역전을 흡수한다(#158 결정 2) — 멤버 행을 잠그고 <b>지금도 {@code ACTIVE}가 아닐 때만</b>
     * 뺀다. 재참여가 먼저 커밋된 뒤 옛 {@code left}가 늦게 처리되면 멤버는 {@code ACTIVE}라 건너뛴다.
     * ZREM은 없는 멤버에도 성공하므로 중복 처리에도 멱등하다.
     */
    private void processMemberLeft(String payloadJson) {
        ChallengeMemberLeftEvent event = deserialize(payloadJson, ChallengeMemberLeftEvent.class,
                KafkaTopic.CHALLENGE_MEMBER_LEFT);

        Optional<ChallengeMember> locked = lockMemberUnlessChallengeDeleted(
                KafkaTopic.CHALLENGE_MEMBER_LEFT, event.challengeId(), event.userId());
        if (locked.isEmpty()) return;
        if (locked.get().getStatus() != MembershipStatus.ACTIVE) {
            rankingRedisRepository.remove(event.challengeId(), event.userId());
        }
    }

    /**
     * 루틴 완료·취소 — routine-service가 계산한 인정 횟수 스냅샷으로 summary를 UPSERT하고 ZSET 점수를 덮어쓴다.
     * 두 이벤트 모두 변경 후 절대값이라 처리 코드가 같다. 스냅샷이 도달 시각까지 담고 있어 이전 이벤트를
     * 몰라도 되므로, 역순·중간 누락이 있어도 가장 큰 revision 하나로 최종 상태가 정해진다.
     */
    private void processExecutionSnapshot(String eventType, String payloadJson) {
        RoutineExecutionCompletedPayload payload = deserialize(payloadJson,
                RoutineExecutionCompletedPayload.class, eventType);
        if (payload.challengeId() == null) return;
        validate(eventType, payload);
        // 이미 존재하는 멤버 행을 잠가 summary 최초 INSERT와 revision 비교도 직렬화한다.
        Optional<ChallengeMember> locked = lockMemberUnlessChallengeDeleted(
                eventType, payload.challengeId(), payload.userId());
        if (locked.isEmpty()) return;
        ChallengeMember member = locked.get();
        ChallengeMemberSummary summary = summaryRepository
                .findByChallengeIdAndUserId(payload.challengeId(), payload.userId())
                .orElseGet(() -> ChallengeMemberSummary.create(payload.challengeId(), payload.userId()));

        if (payload.revision() <= summary.getRevision()) return;
        summary.applyAcceptedCount(payload.acceptedCount(), payload.revision(), toLocal(payload.reachedAt()));
        summaryRepository.save(summary);

        if (member.getStatus() == MembershipStatus.ACTIVE) {
            rankingRedisRepository.updateScore(payload.challengeId(), payload.userId(), payload.acceptedCount());
        }
    }

    /**
     * 멤버 행을 잠가 돌려준다. 멤버가 없으면 챌린지가 있는지 본다 (#159 결정 2-B).
     *
     * <p>챌린지도 없으면 시작 전 빈 챌린지가 하드 삭제된 것이다 — 챌린지 ID는 재사용되지 않고 하드 삭제 경로는
     * 그것 하나뿐이다. 삭제 전에 적재된 이벤트가 늦게 온 정상 흐름이므로 할 일 없이 PROCESSED로 끝낸다.
     * 챌린지는 있는데 멤버만 없으면 진짜 이상이라 지금처럼 실패로 남긴다.
     *
     * <p><b>잠금 순서 계약:</b> summary를 쓰는 경로는 반드시 이 메서드로 멤버 행을 먼저 잠근 뒤에 쓴다.
     * 하드 삭제({@code ChallengeService.hardDelete})가 같은 멤버 행을 summary 삭제보다 먼저 잠가 이 처리기와 줄을 서는 데
     * 이 순서에 기대고 있다. 멤버 행을 잠그지 않고 summary를 쓰는 경로를 만들면 하드 삭제가 FK 위반으로 깨진다.
     */
    private Optional<ChallengeMember> lockMemberUnlessChallengeDeleted(String eventType, Long challengeId, Long userId) {
        Optional<ChallengeMember> member = memberRepository.findLockedByChallengeIdAndUserId(challengeId, userId);
        if (member.isPresent()) {
            return member;
        }
        if (!challengeRepository.existsById(challengeId)) {
            log.info("삭제된 챌린지의 이벤트라 건너뜁니다. eventType={}, challengeId={}, userId={}",
                    eventType, challengeId, userId);
            return Optional.empty();
        }
        throw new BusinessException(INTERNAL_SERVER_ERROR, "랭킹 멤버를 찾을 수 없습니다.");
    }

    private void validate(String eventType, RoutineExecutionCompletedPayload payload) {
        if (payload.challengeId() == null || payload.userId() == null
                || payload.acceptedCount() == null || payload.acceptedCount() < 0
                || payload.revision() == null || payload.revision() <= 0) {
            throw new BusinessException(INTERNAL_SERVER_ERROR,
                    "%s 필수 집계 필드가 누락되었습니다. eventId=%s".formatted(eventType, payload.eventId()));
        }
        // 도달 시각은 인정 횟수와 짝이다 — 1회 이상이면 반드시 있고, 0회면 없어야 한다.
        if ((payload.acceptedCount() > 0) != (payload.reachedAt() != null)) {
            throw new BusinessException(INTERNAL_SERVER_ERROR,
                    "%s acceptedCount와 reachedAt이 짝을 이루지 않습니다. eventId=%s".formatted(eventType, payload.eventId()));
        }
    }

    /** UTC ISO-8601 도달 시각을 서비스 시간대 벽시계로 바꾼다. null(0회)은 그대로 둔다. */
    private LocalDateTime toLocal(String reachedAt) {
        return reachedAt == null ? null : Instant.parse(reachedAt).atZone(clock.getZone()).toLocalDateTime();
    }

    private <T> T deserialize(String message, Class<T> type, String eventType) {
        try {
            return objectMapper.readValue(message, type);
        } catch (JsonProcessingException e) {
            throw new BusinessException(INTERNAL_SERVER_ERROR,
                    "%s 이벤트 역직렬화에 실패했습니다.".formatted(eventType));
        }
    }

    private String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
