package com.routinely.core.exception;

import lombok.Getter;

@Getter
public enum ErrorCode {

    // Common
    VALIDATION_FAILED("VALIDATION_FAILED", "유효성 검사에 실패했습니다.", ErrorStatus.BAD_REQUEST),
    // 프레임워크가 요청 단계에서 거절한 4xx — 상태 코드마다 하나(#217)
    BAD_REQUEST("BAD_REQUEST", "잘못된 요청입니다.", ErrorStatus.BAD_REQUEST),
    NOT_FOUND("NOT_FOUND", "요청한 경로를 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),
    METHOD_NOT_ALLOWED("METHOD_NOT_ALLOWED", "지원하지 않는 HTTP 메서드입니다.", ErrorStatus.METHOD_NOT_ALLOWED),
    NOT_ACCEPTABLE("NOT_ACCEPTABLE", "요청한 응답 형식을 제공할 수 없습니다.", ErrorStatus.NOT_ACCEPTABLE),
    UNSUPPORTED_MEDIA_TYPE("UNSUPPORTED_MEDIA_TYPE", "지원하지 않는 요청 형식입니다.", ErrorStatus.UNSUPPORTED_MEDIA_TYPE),
    UNAUTHORIZED("UNAUTHORIZED", "인증이 필요합니다.", ErrorStatus.UNAUTHORIZED),
    FORBIDDEN("FORBIDDEN", "접근 권한이 없습니다.", ErrorStatus.FORBIDDEN),
    INTERNAL_SERVER_ERROR("INTERNAL_SERVER_ERROR", "서버 오류가 발생했습니다.", ErrorStatus.INTERNAL_SERVER_ERROR),
    TOO_MANY_REQUESTS("TOO_MANY_REQUESTS", "요청 한도를 초과했습니다. 잠시 후 다시 시도해주세요.", ErrorStatus.TOO_MANY_REQUESTS),
    SERVICE_UNAVAILABLE("SERVICE_UNAVAILABLE", "일시적인 서버 문제로 요청을 처리할 수 없습니다. 잠시 후 다시 시도해주세요.", ErrorStatus.SERVICE_UNAVAILABLE),

    // User
    USER_NOT_FOUND("USER_NOT_FOUND", "사용자를 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),
    EMAIL_ALREADY_EXISTS("EMAIL_ALREADY_EXISTS", "이미 사용 중인 이메일입니다.", ErrorStatus.CONFLICT),
    NICKNAME_ALREADY_EXISTS("NICKNAME_ALREADY_EXISTS", "이미 사용 중인 닉네임입니다.", ErrorStatus.CONFLICT),
    NICKNAME_CHANGE_COOLDOWN_ACTIVE("NICKNAME_CHANGE_COOLDOWN_ACTIVE", "닉네임 변경 쿨다운이 아직 끝나지 않았습니다.", ErrorStatus.CONFLICT),
    INVALID_CREDENTIALS("INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않습니다.", ErrorStatus.UNAUTHORIZED),

    // Challenge
    CHALLENGE_NOT_FOUND("CHALLENGE_NOT_FOUND", "챌린지를 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),
    CHALLENGE_ALREADY_JOINED("CHALLENGE_ALREADY_JOINED", "이미 참여한 챌린지입니다.", ErrorStatus.CONFLICT),
    CHALLENGE_FULL("CHALLENGE_FULL", "챌린지 인원이 가득 찼습니다.", ErrorStatus.CONFLICT),
    NOT_CHALLENGE_MEMBER("NOT_CHALLENGE_MEMBER", "챌린지 멤버가 아닙니다.", ErrorStatus.FORBIDDEN),
    CHALLENGE_ALREADY_ACTIVE("CHALLENGE_ALREADY_ACTIVE", "이미 시작된 챌린지에는 참여할 수 없습니다.", ErrorStatus.CONFLICT),
    CHALLENGE_ALREADY_ENDED("CHALLENGE_ALREADY_ENDED", "이미 종료된 챌린지입니다.", ErrorStatus.CONFLICT),
    CHALLENGE_NOT_STARTED("CHALLENGE_NOT_STARTED", "아직 시작되지 않은 챌린지입니다.", ErrorStatus.CONFLICT),
    CHALLENGE_MEMBER_EXPELLED("CHALLENGE_MEMBER_EXPELLED", "강퇴한 사용자는 재참여 할 수 없습니다.", ErrorStatus.FORBIDDEN),

    // Routine
    ROUTINE_TEMPLATE_NOT_FOUND("ROUTINE_TEMPLATE_NOT_FOUND", "루틴 템플릿을 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),
    ROUTINE_NOT_FOUND("ROUTINE_NOT_FOUND", "루틴을 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),
    EXECUTION_NOT_FOUND("EXECUTION_NOT_FOUND", "루틴 수행 기록을 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),
    EXECUTION_ALREADY_COMPLETED("EXECUTION_ALREADY_COMPLETED", "이미 완료된 수행 기록입니다.", ErrorStatus.CONFLICT),
    EXECUTION_BACKFILL_WINDOW_EXCEEDED("EXECUTION_BACKFILL_WINDOW_EXCEEDED", "챌린지 루틴은 지난 3일까지만 인증할 수 있습니다.", ErrorStatus.BAD_REQUEST),

    // Chat
    CHAT_ROOM_NOT_FOUND("CHAT_ROOM_NOT_FOUND", "채팅방을 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),
    CHAT_NOT_MEMBER("CHAT_NOT_MEMBER", "채팅방 멤버가 아닙니다.", ErrorStatus.FORBIDDEN),

    // Notification
    NOTIFICATION_NOT_FOUND("NOTIFICATION_NOT_FOUND", "알림을 찾을 수 없습니다.", ErrorStatus.NOT_FOUND),

    // Storage
    FILE_UPLOAD_FAILED("FILE_UPLOAD_FAILED", "파일 업로드에 실패했습니다.", ErrorStatus.INTERNAL_SERVER_ERROR),
    FILE_DELETE_FAILED("FILE_DELETE_FAILED", "파일 삭제에 실패했습니다.", ErrorStatus.INTERNAL_SERVER_ERROR),
    EMPTY_FILE("EMPTY_FILE", "빈 파일은 업로드할 수 없습니다.", ErrorStatus.BAD_REQUEST),
    UNSUPPORTED_IMAGE_TYPE("UNSUPPORTED_IMAGE_TYPE", "지원하지 않는 이미지 형식입니다.", ErrorStatus.BAD_REQUEST),
    FILE_SIZE_EXCEEDED("FILE_SIZE_EXCEEDED", "파일 크기가 허용 범위를 초과했습니다.", ErrorStatus.BAD_REQUEST),

    // Kafka 리스너 — REST 응답에 쓰이지 않는다. 컨슈머 에러 핸들러가 재시도 없이 DLT로 보낼 메시지를 이 코드로 가린다(#235)
    INVALID_EVENT_MESSAGE("INVALID_EVENT_MESSAGE", "이벤트 메시지 형식이 올바르지 않습니다.", ErrorStatus.INTERNAL_SERVER_ERROR);

    private final String code;
    private final String message;
    private final ErrorStatus status;

    ErrorCode(String code, String message, ErrorStatus status) {
        this.code = code;
        this.message = message;
        this.status = status;
    }
}
