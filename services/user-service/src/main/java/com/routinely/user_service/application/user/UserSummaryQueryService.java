package com.routinely.user_service.application.user;

import com.routinely.user_service.application.user.dto.UserSummaryResult;
import com.routinely.user_service.domain.User;
import com.routinely.user_service.domain.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 다른 서비스가 여러 사용자의 이름 · 이미지를 한 번에 읽는 조회(#153). */
@Service
@Transactional(readOnly = true)
public class UserSummaryQueryService {

    private final UserRepository userRepository;

    public UserSummaryQueryService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    /** 요청한 ID마다 한 항목씩 돌려준다. 사용자 수와 무관하게 {@code IN} 조회 한 번이다. */
    public List<UserSummaryResult> getUsers(Set<Long> userIds) {
        if (userIds.isEmpty()) {
            return List.of();
        }
        Map<Long, User> users = userRepository.findAllByIdIn(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        return userIds.stream()
                .map(id -> users.containsKey(id)
                        ? UserSummaryResult.from(users.get(id))
                        : UserSummaryResult.notFound(id))
                .toList();
    }
}
