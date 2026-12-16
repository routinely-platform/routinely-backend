package com.routinely.routine_service.application.challenge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.routinely.core.constant.KafkaTopics;
import com.routinely.core.exception.BusinessException;
import com.routinely.routine_service.application.challenge.ChallengeMemberLeftPayload.ChallengeStatus;
import com.routinely.routine_service.application.event.RoutineEventPublisher;
import com.routinely.routine_service.application.inbox.InboxEventHandler;
import com.routinely.routine_service.domain.inbox.RoutineInbox;
import com.routinely.routine_service.domain.routine.Routine;
import com.routinely.routine_service.domain.routine.RoutineRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

import static com.routinely.core.exception.ErrorCode.INTERNAL_SERVER_ERROR;

/**
 * {@code challenge.member.left} 처리기 — 탈퇴한 멤버의 챌린지 루틴을 비활성화한다. (#158)
 *
 * <p><b>하드 삭제하지 않는다.</b> 실행 기록이 루틴을 참조하므로 {@link Routine#deactivate()}만 한다. 비활성 루틴은
 * 오늘의 루틴 파생에서 빠지고, 실행 기록 조회는 그대로 된다.
 *
 * <p><b>잠금 조회로 읽는다</b>({@code findLockedByChallengeIdAndUserId}). {@code Routine}에 {@code @DynamicUpdate}가
 * 없어 일반 SELECT 뒤의 UPDATE가 동시에 바뀐 선호값을 덮어쓸 수 있다.
 *
 * <p><b>판정은 탈퇴 시점의 챌린지 상태 × 루틴 유무다</b>(WORKPLAN 결정 1-1 · 1-2).
 * <ul>
 *     <li>{@code WAITING} — 루틴이 있어도 건드리지 않는다. 챌린지 루틴은 {@code challenge.started}에서만 생기므로
 *         시작 전 탈퇴에는 끌 루틴이 원래 없다. 그때 보이는 루틴은 <b>재참여한 뒤의 멤버십</b> 것이다.</li>
 *     <li>그 밖 + 루틴 있음 — 비활성화하고 알림 예약 이벤트({@code active=false})를 같은 트랜잭션에 쌓는다.</li>
 *     <li>그 밖 + 루틴 없음 — {@code challenge.started}가 아직 처리되지 않은 것으로 보고 예외를 던진다.
 *         Inbox 재시도로 기다리고, {@code MAX_RETRY}를 넘으면 FAILED로 남는다(결정 c).</li>
 * </ul>
 *
 * <p><b>트랜잭션을 새로 열지 않는다</b>({@link Propagation#MANDATORY}) — {@code processInbox()}의 트랜잭션에 얹혀
 * 루틴 비활성화 · Outbox · Inbox PROCESSED가 한 번에 커밋된다({@link InboxEventHandler}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChallengeMemberLeftHandler implements InboxEventHandler {

    private final RoutineRepository routineRepository;
    private final RoutineEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    @Override
    public String eventType() {
        return KafkaTopics.CHALLENGE_MEMBER_LEFT;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void handle(RoutineInbox inbox) {
        ChallengeMemberLeftPayload payload = read(inbox);
        require(payload);
        Optional<Routine> routine =
                routineRepository.findLockedByChallengeIdAndUserId(payload.challengeId(), payload.userId());

        // WAITING 판정을 루틴 유무보다 먼저 한다 — 순서를 바꾸면 늦게 처리된 left(WAITING)가 재참여 멤버의 루틴을 끈다.
        if (payload.challengeStatus() == ChallengeMemberLeftPayload.ChallengeStatus.WAITING) {
            log.info("[Inbox] 시작 전 탈퇴라 루틴을 건드리지 않음 - challengeId: {}, userId: {}, routinePresent: {}",
                    payload.challengeId(), payload.userId(), routine.isPresent());
            return;
        }
        if (routine.isPresent()) {
            deactivate(routine.get(), payload);
            return;
        }
        // 예외를 던지면 processInbox() 트랜잭션이 롤백되고, 스케줄러가 별도 트랜잭션으로 retry_count를 올린다.
        throw startedNotYetProcessed(payload);
    }

    /**
     * 루틴을 비활성화하고 알림 예약 이벤트({@code active=false})를 Outbox에 쌓는다.
     *
     * <p>이미 비활성이어도 다시 쌓는다(결정 1-1 · 리뷰 R3) — 개인 루틴 중단({@code RoutineServiceImpl.stop})과 같다.
     * 이벤트는 revision이 붙은 스냅샷이라 소비자가 덮어쓰므로 중복이 무해하다. 중복 수신은 Inbox {@code message_id}가,
     * 처리된 Inbox의 재처리는 {@code RoutineInboxProcessor}의 상태 검사가 이미 거른다.
     */
    void deactivate(Routine routine, ChallengeMemberLeftPayload payload) {
        routine.deactivate();
        eventPublisher.publishNotificationScheduled(routine);
        log.info("[Inbox] 챌린지 탈퇴로 루틴 비활성화 - routineId: {}, challengeId: {}, userId: {}, challengeStatus: {}",
                routine.getId(), payload.challengeId(), payload.userId(), payload.challengeStatus());
    }

    /** 시작 뒤 탈퇴인데 루틴이 없다 — {@code challenge.started}가 아직 처리되지 않았다. 던지면 Inbox 재시도 대상이 된다. */
    static BusinessException startedNotYetProcessed(ChallengeMemberLeftPayload payload) {
        return new BusinessException(INTERNAL_SERVER_ERROR,
                "challenge.member.left 처리 보류 — 탈퇴 시점 %s인데 챌린지 루틴이 없습니다(challenge.started 미처리). challengeId=%s, userId=%s"
                        .formatted(payload.challengeStatus(), payload.challengeId(), payload.userId()));
    }

    private static void require(ChallengeMemberLeftPayload payload) {
        if (payload.challengeId() == null || payload.userId() == null || payload.challengeStatus() == null) {
            throw new BusinessException(INTERNAL_SERVER_ERROR,
                    "challenge.member.left 처리 불가 — 필수 필드가 없습니다. eventId=%s".formatted(payload.eventId()));
        }
    }

    private ChallengeMemberLeftPayload read(RoutineInbox inbox) {
        try {
            return objectMapper.readValue(inbox.getPayload(), ChallengeMemberLeftPayload.class);
        } catch (JsonProcessingException e) {
            throw new BusinessException(INTERNAL_SERVER_ERROR,
                    "challenge.member.left 페이로드를 읽을 수 없습니다. inboxId=" + inbox.getId(), e);
        }
    }
}
