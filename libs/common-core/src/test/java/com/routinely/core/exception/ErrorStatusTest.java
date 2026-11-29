package com.routinely.core.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ErrorStatus")
class ErrorStatusTest {

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "BAD_REQUEST, 400",
            "UNAUTHORIZED, 401",
            "FORBIDDEN, 403",
            "NOT_FOUND, 404",
            "METHOD_NOT_ALLOWED, 405",
            "NOT_ACCEPTABLE, 406",
            "CONFLICT, 409",
            "UNSUPPORTED_MEDIA_TYPE, 415",
            "TOO_MANY_REQUESTS, 429",
            "SERVICE_UNAVAILABLE, 503",
            "INTERNAL_SERVER_ERROR, 500"
    })
    @DisplayName("getCode_각상수_HTTP상태코드반환")
    void getCode_returnsHttpStatusNumber(ErrorStatus status, int expectedCode) {
        assertThat(status.getCode()).isEqualTo(expectedCode);
    }

    @Test
    @DisplayName("values_정의된상수는11개")
    void values_hasElevenConstants() {
        assertThat(ErrorStatus.values()).hasSize(11);
    }
}
