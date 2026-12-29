package com.routinely.challenge_service.infrastructure.grpc;

import com.routinely.proto.user.GetUsersRequest;
import com.routinely.proto.user.GetUsersResponse;
import com.routinely.proto.user.UserGrpcServiceGrpc;
import com.routinely.proto.user.UserStatus;
import com.routinely.proto.user.UserSummary;
import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** 실제 포트에서 도는 가짜 user-service. 정상 · 무응답 · 오류를 바꿔 가며 장애를 재현한다. */
public class FakeUserGrpcServer extends UserGrpcServiceGrpc.UserGrpcServiceImplBase {

    public enum Mode { NORMAL, HANG, UNAVAILABLE }

    private final Map<Long, UserSummary> users = new ConcurrentHashMap<>();
    private final List<List<Long>> requests = new CopyOnWriteArrayList<>();
    private volatile Mode mode = Mode.NORMAL;
    private final Server server;

    public FakeUserGrpcServer() {
        try {
            server = Grpc.newServerBuilderForPort(0, InsecureServerCredentials.create()).addService(this).build().start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void getUsers(GetUsersRequest request, StreamObserver<GetUsersResponse> observer) {
        requests.add(request.getUserIdsList());
        switch (mode) {
            case HANG -> { } // 응답하지 않는다 — 클라이언트 기한이 끊어야 한다
            case UNAVAILABLE -> observer.onError(Status.UNAVAILABLE.asRuntimeException());
            case NORMAL -> {
                GetUsersResponse.Builder response = GetUsersResponse.newBuilder();
                request.getUserIdsList().forEach(id -> response.addUsers(users.getOrDefault(id,
                        UserSummary.newBuilder().setUserId(id).setStatus(UserStatus.NOT_FOUND).build())));
                observer.onNext(response.build());
                observer.onCompleted();
            }
        }
    }

    public void reset() {
        users.clear();
        requests.clear();
        mode = Mode.NORMAL;
    }

    public void active(long id, String nickname, String imageUrl) {
        UserSummary.Builder user = UserSummary.newBuilder().setUserId(id).setStatus(UserStatus.ACTIVE).setNickname(nickname);
        if (imageUrl != null) {
            user.setProfileImageUrl(imageUrl);
        }
        users.put(id, user.build());
    }

    public void withdrawn(long id) {
        users.put(id, UserSummary.newBuilder().setUserId(id).setStatus(UserStatus.WITHDRAWN).build());
    }

    public void mode(Mode mode) {
        this.mode = mode;
    }

    public List<List<Long>> requests() {
        return requests;
    }

    public int port() {
        return server.getPort();
    }

    public void stop() {
        server.shutdownNow();
    }
}
