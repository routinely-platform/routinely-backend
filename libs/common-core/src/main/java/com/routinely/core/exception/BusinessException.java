package com.routinely.core.exception;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import lombok.Getter;

@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public BusinessException(ErrorCode errorCode, String customMessage) {
        super(customMessage);
        this.errorCode = errorCode;
    }

    public BusinessException(ErrorCode errorCode, String customMessage, Throwable cause) {
        super(customMessage, cause);
        this.errorCode = errorCode;
    }

    /**
     * {@code throwable} 또는 그 원인 사슬 어딘가에 {@code errorCode}를 가진 {@link BusinessException}이 있는지 본다.
     *
     * <p>Kafka 컨슈머 에러 핸들러가 쓴다(#235). 리스너가 던진 예외는 컨테이너가
     * {@code ListenerExecutionFailedException}으로 한 겹 이상 감싸 넘기므로 최상위 타입만 봐서는 안 된다.
     *
     * @return 찾으면 true. {@code throwable}이 null이면 false
     */
    public static boolean isCausedBy(Throwable throwable, ErrorCode errorCode) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;
        while (current != null && visited.add(current)) {
            if (current instanceof BusinessException business && business.getErrorCode() == errorCode) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
