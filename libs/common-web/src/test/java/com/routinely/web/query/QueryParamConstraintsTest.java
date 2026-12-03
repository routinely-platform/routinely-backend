package com.routinely.web.query;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("쿼리 파라미터 검증 어노테이션")
class QueryParamConstraintsTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    enum Color { RED, GREEN }

    static class Params {
        @IntParam(message = "limit은 숫자여야 합니다.", min = 1, minMessage = "limit은 1 이상이어야 합니다.",
                max = 200, maxMessage = "limit은 200 이하여야 합니다.", blankMessage = "limit은 필수입니다.")
        String limit;
        @LongParam(message = "id는 숫자여야 합니다.")
        String id;
        @DateParam(message = "date는 YYYY-MM-DD 형식이어야 합니다.", blankInvalid = true)
        String date;
        @DateParam(message = "startDate는 YYYY-MM-DD 형식이어야 합니다.")
        String startDate;
        @EnumParam(type = Color.class, message = "color는 %s 중 하나여야 합니다.")
        String color;
        @BooleanParam(message = "flag는 true 또는 false여야 합니다.")
        String flag;
    }

    private static List<String> messages(Params params) {
        Set<ConstraintViolation<Params>> violations = VALIDATOR.validate(params);
        return violations.stream().map(ConstraintViolation::getMessage).toList();
    }

    @ParameterizedTest(name = "\"{0}\" → {1}")
    @CsvSource(delimiter = '|', value = {
            "abc|limit은 숫자여야 합니다.",
            "2147483648|limit은 숫자여야 합니다.",
            "0x10|limit은 숫자여야 합니다.",
            "0|limit은 1 이상이어야 합니다.",
            "201|limit은 200 이하여야 합니다.",
            "' '|limit은 필수입니다."})
    @DisplayName("정수: 형식 · 오버플로 · 범위 · 공백을 문구 하나로 거부한다")
    void int_rejected(String value, String message) {
        Params p = new Params();
        p.limit = value;
        assertThat(messages(p)).containsExactly(message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "200", " 7 "})
    @NullSource
    @DisplayName("정수: 범위 안 값과 null은 통과한다")
    void int_accepted(String value) {
        Params p = new Params();
        p.limit = value;
        assertThat(messages(p)).isEmpty();
    }

    @Test
    @DisplayName("정규화: 내용이 있으면 trim, 빈 값은 기본값, 공백뿐 · 제어문자만 있는 값은 원문 그대로")
    void normalize_rules() {
        assertThat(QueryValues.normalize(" 2 ")).isEqualTo("2");
        assertThat(QueryValues.normalize("\u00005")).isEqualTo("5");
        assertThat(QueryValues.normalize(" ")).isEqualTo(" ");
        assertThat(QueryValues.normalize("\u0000")).isEqualTo("\u0000");
        assertThat(QueryValues.normalize("\u0000\u3000")).isEqualTo("\u0000\u3000");
        assertThat(QueryValues.normalize("", "0")).isEqualTo("0");
        assertThat(QueryValues.normalize(null, "0")).isNull();
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {"", " ", "\t", "\u0000", "\u0001", "\u3000", "\u0000\u3000", "\u3000\u0000",
            "\u0000 \u3000", "\u00005", " 5 ", "\u30005", "5",
            // isWhitespace()가 false인 공백 — isBlank()가 공백으로 보지 않는 경계
            "\u00A0", "\u0000\u00A0", "\u0000\u2007", "\u0000\u202F5"})
    @DisplayName("불변식: 정규화는 값 없음 판정과 변환에 쓰는 trim 값을 바꾸지 않는다(직접 파싱하던 때와 같은 판정)")
    void normalize_preservesAbsenceAndTrimmedValue(String raw) {
        String normalized = QueryValues.normalize(raw);
        assertThat(QueryValues.isAbsent(normalized)).isEqualTo(QueryValues.isAbsent(raw));
        assertThat(normalized.trim()).isEqualTo(raw.trim());
    }

    @Test
    @DisplayName("long: 오버플로는 거부, 공백뿐인 값은 값 없음")
    void long_rules() {
        Params p = new Params();
        p.id = "9223372036854775808";
        assertThat(messages(p)).containsExactly("id는 숫자여야 합니다.");
        p.id = " ";
        assertThat(messages(p)).isEmpty();
    }

    @Test
    @DisplayName("날짜: 없는 날짜와 다른 형식은 거부, blankInvalid면 빈 값도 거부")
    void date_rules() {
        Params p = new Params();
        p.date = "2026-02-30";
        assertThat(messages(p)).containsExactly("date는 YYYY-MM-DD 형식이어야 합니다.");
        p.date = "11/30/26";
        assertThat(messages(p)).containsExactly("date는 YYYY-MM-DD 형식이어야 합니다.");
        p.date = "";
        assertThat(messages(p)).containsExactly("date는 YYYY-MM-DD 형식이어야 합니다.");
        p.date = " 2026-11-30 ";
        assertThat(messages(p)).isEmpty();
        p.startDate = " ";
        assertThat(messages(p)).isEmpty();
    }

    @Test
    @DisplayName("enum: 대소문자를 구분하고 허용값 목록을 문구에 넣는다")
    void enum_rules() {
        Params p = new Params();
        p.color = "red";
        assertThat(messages(p)).containsExactly("color는 RED, GREEN 중 하나여야 합니다.");
        p.color = " RED ";
        assertThat(messages(p)).isEmpty();
    }

    @Test
    @DisplayName("불리언: true · false만(대소문자 무시), yes · 1은 거부")
    void boolean_rules() {
        Params p = new Params();
        for (String ok : List.of("true", "FALSE", " True ")) {
            p.flag = ok;
            assertThat(messages(p)).isEmpty();
        }
        for (String bad : List.of("yes", "1", "on")) {
            p.flag = bad;
            assertThat(messages(p)).containsExactly("flag는 true 또는 false여야 합니다.");
        }
    }
}
