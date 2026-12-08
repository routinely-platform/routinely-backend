package com.routinely.web.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.Part;
import java.io.Serializable;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/** 계약 테스트가 핸들러에서 따로 계산하는 기대값(#219) — Customizer와 다르게 구현한 판정이 맞는지 본다 */
@DisplayName("OpenApiContract 기대값 판정")
class OpenApiContractExpectationTest {

    @Test
    @DisplayName("문자열에서 바꿔야 하는 타입 — 컬렉션 · 배열은 원소, Optional은 안쪽(와일드카드는 상한)으로 본다")
    void convertsFromString() {
        assertThat(OpenApiContract.convertsFromString(parameter("longValue"))).isTrue();
        assertThat(OpenApiContract.convertsFromString(parameter("longList"))).isTrue();
        assertThat(OpenApiContract.convertsFromString(parameter("longArray"))).isTrue();
        assertThat(OpenApiContract.convertsFromString(parameter("optionalLongList"))).isTrue();
        assertThat(OpenApiContract.convertsFromString(parameter("wildcardLongList"))).isTrue();

        assertThat(OpenApiContract.convertsFromString(parameter("stringValue"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("stringList"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("rawList"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("optionalWildcardStringList"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("optionalAny"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("optionalSuperString"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("namedQueryMap"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("charSequence"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("charSequenceList"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("boundedTypeVariable"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("part"))).isFalse();
        assertThat(OpenApiContract.convertsFromString(parameter("partList"))).isFalse();
    }

    @Test
    @DisplayName("상위 클래스의 제네릭 T는 핸들러 클래스가 정한 타입으로 본다")
    void convertsFromString_inheritedGeneric() throws NoSuchMethodException {
        Method method = GenericQueries.class.getDeclaredMethod("query", Object.class);

        assertThat(OpenApiContract.convertsFromString(
                new MethodParameter(method, 0).withContainingClass(StringQueries.class))).isFalse();
        assertThat(OpenApiContract.convertsFromString(
                new MethodParameter(method, 0).withContainingClass(LongQueries.class))).isTrue();
    }

    @Test
    @DisplayName("이름 없는 Map(쿼리 · 경로 변수 전체)만 전체 바인딩으로 본다")
    void bindsAllValues() {
        assertThat(OpenApiContract.bindsAllValues(parameter("queryMap"))).isTrue();
        assertThat(OpenApiContract.bindsAllValues(parameter("queryMultiValueMap"))).isTrue();
        assertThat(OpenApiContract.bindsAllValues(parameter("pathMap"))).isTrue();
        assertThat(OpenApiContract.bindsAllValues(parameter("blankNamedQueryMap"))).isTrue();

        assertThat(OpenApiContract.bindsAllValues(parameter("namedQueryMap"))).isFalse();
        assertThat(OpenApiContract.bindsAllValues(parameter("longValue"))).isFalse();
    }

    private static MethodParameter parameter(String methodName) {
        Method method = Arrays.stream(Samples.class.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(methodName))
                .findFirst()
                .orElseThrow();
        return new MethodParameter(method, 0);
    }

    @SuppressWarnings({"unused", "rawtypes"})
    static class Samples {

        void longValue(@RequestParam Long value) {
        }

        void longList(@RequestParam List<Long> values) {
        }

        void longArray(@RequestParam Long[] values) {
        }

        void optionalLongList(@RequestParam Optional<List<Long>> values) {
        }

        void wildcardLongList(@RequestParam List<? extends Long> values) {
        }

        void stringValue(@RequestParam String value) {
        }

        void stringList(@RequestParam List<String> values) {
        }

        void rawList(@RequestParam List values) {
        }

        void optionalWildcardStringList(@RequestParam Optional<? extends List<String>> values) {
        }

        void queryMap(@RequestParam Map<String, Long> query) {
        }

        void queryMultiValueMap(@RequestParam MultiValueMap<String, Long> query) {
        }

        void pathMap(@PathVariable Map<String, Long> paths) {
        }

        void namedQueryMap(@RequestParam("filter") Map<String, String> filter) {
        }

        void blankNamedQueryMap(@RequestParam(" ") Map<String, String> query) {
        }

        void optionalAny(@RequestParam Optional<?> value) {
        }

        void optionalSuperString(@RequestParam Optional<? super String> value) {
        }

        void charSequence(@RequestParam CharSequence value) {
        }

        void part(@RequestParam Part part) {
        }

        void partList(@RequestParam List<Part> parts) {
        }

        void charSequenceList(@RequestParam List<CharSequence> values) {
        }

        <T extends CharSequence & Serializable> void boundedTypeVariable(@RequestParam T value) {
        }
    }

    @SuppressWarnings("unused")
    abstract static class GenericQueries<T> {

        void query(@RequestParam(required = false) T value) {
        }
    }

    static class StringQueries extends GenericQueries<String> {
    }

    static class LongQueries extends GenericQueries<Long> {
    }
}
