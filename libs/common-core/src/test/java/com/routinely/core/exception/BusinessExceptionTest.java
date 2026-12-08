package com.routinely.core.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("BusinessException")
class BusinessExceptionTest {

    @Test
    @DisplayName("생성_ErrorCode만전달_기본메시지사용")
    void constructor_errorCodeOnly_usesDefaultMessage() {
        BusinessException exception = new BusinessException(ErrorCode.USER_NOT_FOUND);

        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.USER_NOT_FOUND);
        assertThat(exception.getMessage()).isEqualTo(ErrorCode.USER_NOT_FOUND.getMessage());
    }

    @Test
    @DisplayName("생성_커스텀메시지전달_커스텀메시지사용")
    void constructor_customMessage_overridesDefault() {
        BusinessException exception =
                new BusinessException(ErrorCode.USER_NOT_FOUND, "user:42 를 찾을 수 없습니다.");

        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.USER_NOT_FOUND);
        assertThat(exception.getMessage()).isEqualTo("user:42 를 찾을 수 없습니다.");
    }

    @Test
    @DisplayName("생성_원인예외전달_cause보존")
    void constructor_cause_preservesCause() {
        RuntimeException cause = new RuntimeException("database unavailable");

        BusinessException exception =
                new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "처리에 실패했습니다.", cause);

        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_SERVER_ERROR);
        assertThat(exception.getMessage()).isEqualTo("처리에 실패했습니다.");
        assertThat(exception.getCause()).isSameAs(cause);
    }

    @Test
    @DisplayName("RuntimeException을상속하여unchecked")
    void isRuntimeException() {
        assertThat(new BusinessException(ErrorCode.FORBIDDEN))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("isCausedBy_최상위예외가해당코드면_true")
    void isCausedBy_topLevel_true() {
        BusinessException exception = new BusinessException(ErrorCode.INVALID_EVENT_MESSAGE);

        assertThat(BusinessException.isCausedBy(exception, ErrorCode.INVALID_EVENT_MESSAGE)).isTrue();
    }

    @Test
    @DisplayName("isCausedBy_다른예외로감싸져있어도_원인사슬에서찾는다")
    void isCausedBy_wrapped_true() {
        BusinessException cause = new BusinessException(ErrorCode.INVALID_EVENT_MESSAGE);
        RuntimeException wrapped = new RuntimeException("listener failed", new IllegalStateException("inner", cause));

        assertThat(BusinessException.isCausedBy(wrapped, ErrorCode.INVALID_EVENT_MESSAGE)).isTrue();
    }

    @Test
    @DisplayName("isCausedBy_바깥BusinessException의코드가달라도_안쪽원인까지본다")
    void isCausedBy_outerDifferentCode_looksDeeper() {
        BusinessException inner = new BusinessException(ErrorCode.INVALID_EVENT_MESSAGE);
        BusinessException outer = new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "처리 실패", inner);

        assertThat(BusinessException.isCausedBy(outer, ErrorCode.INVALID_EVENT_MESSAGE)).isTrue();
    }

    @Test
    @DisplayName("isCausedBy_다른코드만있으면_false")
    void isCausedBy_otherCodeOnly_false() {
        RuntimeException wrapped = new RuntimeException(new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR));

        assertThat(BusinessException.isCausedBy(wrapped, ErrorCode.INVALID_EVENT_MESSAGE)).isFalse();
    }

    @Test
    @DisplayName("isCausedBy_BusinessException이없으면_false")
    void isCausedBy_noBusinessException_false() {
        RuntimeException wrapped = new RuntimeException(new IllegalStateException("database unavailable"));

        assertThat(BusinessException.isCausedBy(wrapped, ErrorCode.INVALID_EVENT_MESSAGE)).isFalse();
    }

    @Test
    @DisplayName("isCausedBy_null이면_false")
    void isCausedBy_null_false() {
        assertThat(BusinessException.isCausedBy(null, ErrorCode.INVALID_EVENT_MESSAGE)).isFalse();
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @DisplayName("isCausedBy_원인사슬이고리를이뤄도_끝난다")
    void isCausedBy_cyclicCause_terminates() {
        CyclicException first = new CyclicException();
        CyclicException second = new CyclicException();
        first.next = second;
        second.next = first;

        assertThat(BusinessException.isCausedBy(first, ErrorCode.INVALID_EVENT_MESSAGE)).isFalse();
    }

    /** getCause()를 덮어써 고리를 만든다 — initCause()가 막지 못하는 사슬을 흉내 낸다. */
    private static final class CyclicException extends RuntimeException {
        private Throwable next;

        @Override
        public synchronized Throwable getCause() {
            return next;
        }
    }
}
