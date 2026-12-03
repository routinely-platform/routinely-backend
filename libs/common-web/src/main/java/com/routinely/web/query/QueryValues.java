package com.routinely.web.query;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * 쿼리 DTO가 원문(String)을 정규화하고 변환할 때 쓰는 규칙(#225).
 *
 * <p>쿼리 DTO 필드는 원문을 String으로 들고 있고, 검증 어노테이션({@link IntParam} 등)이 변환 가능 여부를 본다.
 * 검증을 통과한 뒤 DTO의 변환 메서드가 여기 {@code toXxx}로 실제 값을 만든다. 검증기와 변환이 같은 규칙을 쓴다.
 *
 * <ul>
 *   <li><b>값 없음</b> — null이거나 공백뿐인 문자열. {@code toXxx}는 null을 돌려준다
 *   <li><b>trim</b> — 내용이 있는 값만 앞뒤 공백을 지운다. 공백뿐인 값은 그대로 둔다(필수 필드가 거부할 수 있게)
 * </ul>
 */
public final class QueryValues {

    private QueryValues() {
    }

    /**
     * setter용 — 내용이 있으면 trim, 아니면 원문 그대로(빈 문자열 · 공백뿐 포함).
     *
     * <p><b>불변식 — trim이 "값 없음" 판정({@link #isAbsent})을 바꾸지 않는다.</b> {@code trim()}은 U+0020 이하만 지우고
     * {@code isBlank()}는 유니코드 공백 문자를 본다. 그래서 NUL({@code %00})만 있는 값은 trim하면 빈 문자열이 되고,
     * NUL 뒤에 전각 공백이 붙은 값({@code %00%E3%80%80})은 trim하면 공백뿐인 값이 된다. 둘 다 "값 없음"으로 통과하면
     * 직접 파싱하던 때 400이던 입력을 받게 된다. 그래서 trim 결과가 공백뿐이면 원문을 둔다 — 검증기가 변환에 실패해
     * 같은 형식 오류를 낸다. 변환({@code toXxx})은 다시 trim하므로 파싱하는 값도 직접 파싱하던 때와 같다.
     */
    public static @Nullable String normalize(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        String trimmed = raw.trim();
        return trimmed.isBlank() ? raw : trimmed;
    }

    /**
     * 기본값이 있는 필드의 setter용 — 빈 문자열이면 기본값, 그 밖에는 {@link #normalize(String)}.
     * 공백뿐인 값은 빈 문자열이 아니므로 기본값으로 바꾸지 않는다({@code @RequestParam(defaultValue)}와 같은 동작).
     */
    public static @Nullable String normalize(@Nullable String raw, String defaultValue) {
        if (raw != null && raw.isEmpty()) {
            return defaultValue;
        }
        return normalize(raw);
    }

    public static boolean isAbsent(@Nullable String raw) {
        return raw == null || raw.isBlank();
    }

    /** @throws NumberFormatException 정수가 아니거나 int 범위를 넘을 때 */
    public static @Nullable Integer toInt(@Nullable String raw) {
        return isAbsent(raw) ? null : Integer.parseInt(raw.trim());
    }

    /** @throws NumberFormatException 정수가 아니거나 long 범위를 넘을 때 */
    public static @Nullable Long toLong(@Nullable String raw) {
        return isAbsent(raw) ? null : Long.parseLong(raw.trim());
    }

    /** ISO 날짜(YYYY-MM-DD). 없는 날짜(2026-02-30)도 거부한다. @throws DateTimeParseException */
    public static @Nullable LocalDate toDate(@Nullable String raw) {
        return isAbsent(raw) ? null : LocalDate.parse(raw.trim());
    }

    /** 변환할 수 없으면 null — 조합 검사가 형식 오류를 다시 내지 않도록 쓴다. */
    public static @Nullable LocalDate toDateOrNull(@Nullable String raw) {
        try {
            return toDate(raw);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** 이름이 정확히 같아야 한다(대소문자 구분). @throws IllegalArgumentException */
    public static <E extends Enum<E>> @Nullable E toEnum(@Nullable String raw, Class<E> type) {
        return isAbsent(raw) ? null : Enum.valueOf(type, raw.trim());
    }

    /** {@code true} · {@code false}만 받는다(대소문자 무시). @throws IllegalArgumentException */
    public static @Nullable Boolean toBoolean(@Nullable String raw) {
        if (isAbsent(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }
        if (trimmed.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }
        throw new IllegalArgumentException("not a boolean: " + raw);
    }

    /** enum 상수 이름을 선언 순서대로 {@code ", "}로 잇는다 — 오류 문구의 허용값 목록. */
    public static String names(Class<? extends Enum<?>> type) {
        return Arrays.stream(type.getEnumConstants()).map(Enum::name).collect(Collectors.joining(", "));
    }
}
