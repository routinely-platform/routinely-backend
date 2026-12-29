package com.routinely.user_service.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByIdAndIsActiveTrue(Long id);

    Optional<User> findByEmailAndIsActiveTrue(String email);

    /** 활성 여부와 무관하게 읽는다 — 탈퇴한 사용자와 없는 ID를 구분하기 위해서다. */
    List<User> findAllByIdIn(Collection<Long> ids);

    boolean existsByEmail(String email);

    boolean existsByNickname(String nickname);
}
