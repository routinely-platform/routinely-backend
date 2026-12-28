package com.routinely.user_service.application.user.dto;

import com.routinely.user_service.domain.User;

/**
 * 다른 서비스에 돌려주는 사용자 요약.
 *
 * @param nickname        {@link Status#ACTIVE}일 때만 있다
 * @param profileImageUrl {@link Status#ACTIVE}이고 이미지를 등록했을 때만 있다
 */
public record UserSummaryResult(Long userId, Status status, String nickname, String profileImageUrl) {

    public enum Status { ACTIVE, WITHDRAWN, NOT_FOUND }

    /** 탈퇴해도 행에는 닉네임 · 이미지가 남아 있다. 여기서 빼야 밖으로 나가지 않는다. */
    public static UserSummaryResult from(User user) {
        if (!user.isActive()) {
            return new UserSummaryResult(user.getId(), Status.WITHDRAWN, null, null);
        }
        return new UserSummaryResult(user.getId(), Status.ACTIVE, user.getNickname(), user.getProfileImageUrl());
    }

    public static UserSummaryResult notFound(Long userId) {
        return new UserSummaryResult(userId, Status.NOT_FOUND, null, null);
    }
}
