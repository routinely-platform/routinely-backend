package com.routinely.core.exception;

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
        // TODO(human): throwable에서 시작해 getCause()를 따라가며 errorCode가 같은 BusinessException을 찾는다
        // HINT: 원인이 자기 자신을 가리키거나 사슬이 고리를 이루는 예외도 있다 — 무한 루프에 빠지지 않게 멈출 조건을 둔다
        // HINT: 처음 만난 BusinessException의 코드가 다르면 그 아래 원인까지 계속 본다(테스트가 기대를 적어 두었다)
        // REFERENCE: BusinessExceptionTest의 isCausedBy_* 테스트, Spring Kafka ListenerExecutionFailedException
        return false;
    }
}
