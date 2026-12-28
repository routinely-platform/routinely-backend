package com.routinely.user_service.presentation.grpc;

import com.routinely.proto.user.GetUsersRequest;
import com.routinely.proto.user.GetUsersResponse;
import com.routinely.proto.user.UserGrpcServiceGrpc;
import com.routinely.proto.user.UserStatus;
import com.routinely.proto.user.UserSummary;
import com.routinely.user_service.application.user.UserSummaryQueryService;
import com.routinely.user_service.application.user.dto.UserSummaryResult;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.extern.slf4j.Slf4j;
import org.springframework.grpc.server.service.GrpcService;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * user-service gRPC 서버 어댑터. 계약은 {@code user_service.proto}와 grpc-spec.md에 있다.
 *
 * <p>탈퇴 · 없는 ID는 응답의 상태로 전달하고, gRPC Status는 잘못된 요청(INVALID_ARGUMENT)과
 * 내부 오류(INTERNAL)에만 쓴다. 입력 검증은 이 계층에서만 한다.
 */
@Slf4j
@GrpcService
public class UserGrpcServer extends UserGrpcServiceGrpc.UserGrpcServiceImplBase {

    /** 한 번에 조회할 수 있는 인원. 중복을 제거한 뒤 센다. */
    static final int MAX_USERS = 100;

    private final UserSummaryQueryService userSummaryQueryService;

    public UserGrpcServer(UserSummaryQueryService userSummaryQueryService) {
        this.userSummaryQueryService = userSummaryQueryService;
    }

    @Override
    public void getUsers(GetUsersRequest request, StreamObserver<GetUsersResponse> responseObserver) {
        Set<Long> userIds = new LinkedHashSet<>(request.getUserIdsList());
        String invalidReason = findInvalidReason(userIds);
        if (invalidReason != null) {
            log.warn("[gRPC] GetUsers 잘못된 요청 - {}", invalidReason);
            responseObserver.onError(Status.INVALID_ARGUMENT.withDescription(invalidReason).asRuntimeException());
            return;
        }

        GetUsersResponse response;
        try {
            GetUsersResponse.Builder builder = GetUsersResponse.newBuilder();
            userSummaryQueryService.getUsers(userIds).forEach(user -> builder.addUsers(toProto(user)));
            response = builder.build();
        } catch (Exception e) {
            log.error("[gRPC] GetUsers 처리 중 오류 발생", e);
            responseObserver.onError(Status.INTERNAL.withDescription("내부 오류가 발생했습니다.").asRuntimeException());
            return;
        }
        responseObserver.onNext(response);
        responseObserver.onCompleted();
    }

    private static String findInvalidReason(Set<Long> userIds) {
        if (userIds.stream().anyMatch(id -> id <= 0)) {
            return "user_ids는 1 이상이어야 합니다.";
        }
        if (userIds.size() > MAX_USERS) {
            return "user_ids는 중복을 제외하고 " + MAX_USERS + "명 이하여야 합니다.";
        }
        return null;
    }

    private static UserSummary toProto(UserSummaryResult user) {
        UserSummary.Builder builder = UserSummary.newBuilder()
                .setUserId(user.userId())
                .setStatus(switch (user.status()) {
                    case ACTIVE -> UserStatus.ACTIVE;
                    case WITHDRAWN -> UserStatus.WITHDRAWN;
                    case NOT_FOUND -> UserStatus.NOT_FOUND;
                });
        if (user.nickname() != null) {
            builder.setNickname(user.nickname());
        }
        if (user.profileImageUrl() != null) {
            builder.setProfileImageUrl(user.profileImageUrl());
        }
        return builder.build();
    }
}
