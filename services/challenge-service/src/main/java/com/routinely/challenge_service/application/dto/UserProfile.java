package com.routinely.challenge_service.application.dto;

/**
 * 화면에 붙일 다른 사용자의 이름 · 이미지.
 *
 * @param nickname        탈퇴했거나 가져오지 못했으면 null
 * @param profileImageUrl 등록하지 않았거나, 탈퇴했거나, 가져오지 못했으면 null
 * @param withdrawn       탈퇴한 사용자임을 user-service가 확인해 준 경우에만 true. 조회 실패는 false다
 */
public record UserProfile(String nickname, String profileImageUrl, boolean withdrawn) {

    /** 이름을 가져오지 못했다 — 조회 실패이거나 user-service에 없는 ID다. */
    public static final UserProfile UNKNOWN = new UserProfile(null, null, false);

    public static final UserProfile WITHDRAWN = new UserProfile(null, null, true);
}
