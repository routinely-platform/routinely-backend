package com.routinely.challenge_service.presentation.rest.challenge.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * 챌린지 탈퇴 요청 본문. 본문 자체가 선택이다 — 없거나 {@code newLeaderUserId}가 null이면 자동 승계한다.
 *
 * @param newLeaderUserId 방장이 나가며 지목하는 다음 방장. 요청자가 방장이고, 대상이 자신이 아닌 활성 멤버여야 한다.
 *                        JSON 정수나 null만 받는다({@link StrictLongDeserializer})
 */
public record LeaveChallengeRequest(
        @Schema(description = "다음 방장으로 지목할 사용자 ID. 방장만 보낼 수 있고, 자신이 아닌 활성 멤버여야 한다. "
                + "없거나 null이면 가장 먼저 참여한 멤버가 승계한다. JSON 정수만 받는다(소수 · 문자열은 400).",
                example = "42", nullable = true)
        @JsonDeserialize(using = StrictLongDeserializer.class)
        Long newLeaderUserId) {

    /**
     * JSON 정수 토큰만 {@code Long}으로 받는다.
     *
     * <p>Jackson 기본값은 {@code 42.9}를 42로 자르고, {@code "42"}를 숫자로, {@code ""}를 null로 바꿔 받는다.
     * 이 필드는 다른 사람을 방장으로 만들고, null이면 혼자 남은 시작 전 챌린지를 되돌릴 수 없게 지운다.
     * 그래서 바꿔 받지 않고 거절한다 — 예외는 본문을 읽지 못한 것으로 처리되어 400 {@code BAD_REQUEST}가 된다.
     * {@code long} 범위를 넘는 정수도 파서가 거절한다. JSON {@code null}은 이 메서드를 거치지 않고 null이 된다.
     */
    public static final class StrictLongDeserializer extends ValueDeserializer<Long> {

        @Override
        public Long deserialize(JsonParser p, DeserializationContext ctxt) {
            if (p.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                return ctxt.reportInputMismatch(this, "newLeaderUserId는 JSON 정수여야 합니다.");
            }
            return p.getLongValue();
        }
    }
}
