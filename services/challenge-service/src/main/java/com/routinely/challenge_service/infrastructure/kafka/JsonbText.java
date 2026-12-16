package com.routinely.challenge_service.infrastructure.kafka;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/**
 * Inbox {@code payload}(jsonb)에 원문을 그대로 넣을 수 있는지 본다. (#158 리뷰)
 *
 * <p>PostgreSQL jsonb는 문법상 맞는 JSON 중에서도 두 가지를 거절한다 — 문자열 · 키 안의 U+0000(NUL) 이스케이프와
 * 짝 없는 서로게이트 이스케이프(예: 상위 서로게이트 하나만). Jackson은 둘 다 받아 주므로 리스너가 저장을 시도하고,
 * 그 실패는 저장 장애로 분류돼 백오프를 다 쓴 뒤에야 DLT로 간다. 재시도로 복구되지 않는 입력이라 형식 오류로 먼저 거른다.
 * 그 밖의 제어 문자(U+0001 등)는 jsonb가 받는다.
 *
 * <p><b>정수가 아닌 숫자도 거절한다.</b> jsonb는 {@code 1e131072} · {@code 1e-16384}를 범위 초과로 거절하고,
 * {@code 1e1000}은 받지만 1,001자리 정수로 바꿔 돌려줘 처리 단계의 재역직렬화(Jackson 숫자 길이 한도 1,000)에서
 * 영구 실패한다. 이벤트 계약의 숫자 필드는 모두 정수(ID · 개수 · revision)라 실수 표기는 받을 이유가 없다.
 * 정수 리터럴은 Jackson이 1,000자리를 넘으면 트리를 읽을 때 이미 거절하고, 그 안의 값은 jsonb가 그대로 돌려준다.
 */
final class JsonbText {

    private JsonbText() {
    }

    /** 트리의 모든 키 · 문자열 값이 jsonb에 들어가고 모든 숫자가 정수면 true. */
    static boolean storable(JsonNode node) {
        if (node.isNumber()) {
            return node.isIntegralNumber();
        }
        if (node.isTextual()) {
            return storable(node.textValue());
        }
        if (node.isObject()) {
            for (Map.Entry<String, JsonNode> field : node.properties()) {
                if (!storable(field.getKey()) || !storable(field.getValue())) {
                    return false;
                }
            }
            return true;
        }
        if (node.isArray()) {
            for (JsonNode child : node) {
                if (!storable(child)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean storable(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == 0) {
                return false;
            }
            if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                i++;
            } else if (Character.isSurrogate(c)) {
                return false;
            }
        }
        return true;
    }
}
