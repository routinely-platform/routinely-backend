package com.routinely.challenge_service.presentation.rest.challenge;

import com.routinely.challenge_service.application.ChallengeCreationService;
import com.routinely.challenge_service.application.ChallengeImageService;
import com.routinely.challenge_service.application.ChallengeLeaveService;
import com.routinely.challenge_service.application.ChallengeProfileQueryService;
import com.routinely.challenge_service.application.ChallengeService;
import com.routinely.challenge_service.application.dto.ChallengeImageUploadCommand;
import com.routinely.challenge_service.application.dto.ChallengeListResult;
import com.routinely.challenge_service.application.dto.ChallengeMemberResult;
import com.routinely.challenge_service.application.dto.ChallengeMembersView;
import com.routinely.challenge_service.application.dto.ChallengeRankingView;
import com.routinely.challenge_service.application.dto.ChallengeResult;
import com.routinely.challenge_service.domain.challenge.ChallengeSearchCondition;
import com.routinely.challenge_service.domain.challenge.MyChallengeSearchCondition;
import com.routinely.challenge_service.presentation.rest.challenge.dto.request.CreateChallengeRequest;
import com.routinely.challenge_service.presentation.rest.challenge.dto.request.LeaveChallengeRequest;
import com.routinely.challenge_service.presentation.rest.challenge.dto.request.UpdateChallengeRequest;
import com.routinely.challenge_service.presentation.rest.challenge.dto.response.ChallengeDetailResponse;
import com.routinely.challenge_service.presentation.rest.challenge.dto.response.ChallengeListResponse;
import com.routinely.challenge_service.presentation.rest.challenge.dto.response.ChallengeMemberListItemResponse;
import com.routinely.challenge_service.presentation.rest.challenge.dto.response.ChallengeMemberResponse;
import com.routinely.challenge_service.presentation.rest.challenge.dto.response.ChallengeRankingResponse;
import com.routinely.challenge_service.presentation.rest.challenge.dto.response.ChallengeResponse;
import com.routinely.core.constant.HeaderConstants;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.response.ApiResponse;
import com.routinely.web.openapi.ApiErrorCode;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.util.List;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.ResponseStatus;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;

import static org.springframework.http.HttpStatus.CREATED;

@RestController
@RequestMapping("/api/v1/challenges")
public class ChallengeController {

    private final ChallengeService challengeService;
    private final ChallengeCreationService challengeCreationService;
    private final ChallengeProfileQueryService challengeProfileQueryService;
    private final ChallengeImageService challengeImageService;
    private final ChallengeLeaveService challengeLeaveService;

    public ChallengeController(ChallengeService challengeService,
                               ChallengeCreationService challengeCreationService,
                               ChallengeProfileQueryService challengeProfileQueryService,
                               ChallengeImageService challengeImageService,
                               ChallengeLeaveService challengeLeaveService) {
        this.challengeService = challengeService;
        this.challengeCreationService = challengeCreationService;
        this.challengeProfileQueryService = challengeProfileQueryService;
        this.challengeImageService = challengeImageService;
        this.challengeLeaveService = challengeLeaveService;
    }

    @PostMapping
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "없거나 비활성인 카테고리 코드")
    @ApiErrorCode(value = ErrorCode.SERVICE_UNAVAILABLE, reason = "routine-service에 활성 카테고리를 확인할 수 없다(Fail Closed)")
    @ResponseStatus(CREATED) // 명세에 201을 적는다(springdoc은 ResponseEntity.status를 읽지 못한다). 실제 상태는 아래 ResponseEntity
    public ResponseEntity<ApiResponse<ChallengeResponse>> createChallenge(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestBody @Valid CreateChallengeRequest request) {

        ChallengeResult result = challengeCreationService.createChallenge(userId, request.toCommand());
        return ResponseEntity.status(CREATED)
                .body(ApiResponse.ok("챌린지가 생성되었습니다.", ChallengeResponse.from(result)));
    }

    @PatchMapping("/{id}")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_FOUND)
    @ApiErrorCode(ErrorCode.NOT_CHALLENGE_MEMBER)
    @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "방장이 아니다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "공개 여부 외의 값을 바꾸는데 대기 중(WAITING)인 챌린지가 아니다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "종료된 챌린지에 공개 여부를 보낸다(지금과 같은 값이어도 거절)")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "시작일이 오늘보다 이전")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "다른 멤버가 있는데 제목 · 루틴 제목 · 시작일 · 종료일을 바꾸거나 최대 인원을 줄이려 한다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "바꾼 뒤 종료일이 시작일보다 빠르거나 기간 상한을 넘는다. 한쪽 날짜만 보내도 저장된 다른 쪽과 합쳐 본다")
    public ResponseEntity<ApiResponse<ChallengeResponse>> updateChallenge(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestBody @Valid UpdateChallengeRequest request,
            @PathVariable("id") Long challengeId) {

        ChallengeResult result = challengeService.updateChallenge(challengeId, userId, request.toCommand());
        return ResponseEntity.ok(ApiResponse.ok("챌린지가 수정되었습니다.", ChallengeResponse.from(result)));
    }

    @GetMapping("/me")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "page · size가 공백뿐이거나 숫자가 아니거나, page < 0 · size < 1")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "status · sort가 허용 값이 아니다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "종료 임박순(END_IMMINENT)을 ENDED 상태와 함께 조회한다")
    public ResponseEntity<ApiResponse<ChallengeListResponse>> getMyJoinedChallenges(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestParam(defaultValue = "0") String page,
            @RequestParam(defaultValue = "20") String size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) List<String> categoryCode,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String sort) {

        Pageable pageable = ChallengeQueryParser.pageable(page, size);
        MyChallengeSearchCondition cond = ChallengeQueryParser.myCondition(keyword, categoryCode, status, sort);
        ChallengeListResult result = challengeService.getMyJoinedChallenges(userId, cond, pageable);
        return ResponseEntity.ok(ApiResponse.ok("참여 중인 챌린지 목록이 조회되었습니다.", ChallengeListResponse.from(result)));
    }

    @GetMapping
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "page · size가 공백뿐이거나 숫자가 아니거나, page < 0 · size < 1")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "sort가 허용 값이 아니다")
    public ResponseEntity<ApiResponse<ChallengeListResponse>> getPublicChallenges(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestParam(defaultValue = "0") String page,
            @RequestParam(defaultValue = "20") String size,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) List<String> categoryCode,
            @RequestParam(required = false) String sort) {

        Pageable pageable = ChallengeQueryParser.pageable(page, size);
        ChallengeSearchCondition cond = ChallengeQueryParser.publicCondition(keyword, categoryCode, sort);
        ChallengeListResult result = challengeService.getPublicChallenges(userId, cond, pageable);
        return ResponseEntity.ok(ApiResponse.ok("공개 챌린지 목록이 조회되었습니다.", ChallengeListResponse.from(result)));
    }

    @GetMapping("/{id}")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_FOUND)
    @ApiErrorCode(ErrorCode.NOT_CHALLENGE_MEMBER)
    public ResponseEntity<ApiResponse<ChallengeDetailResponse>> getChallengeDetail(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long id) {

        ChallengeResult result = challengeService.getChallengeDetail(id, userId);
        return ResponseEntity.ok(ApiResponse.ok("챌린지가 조회되었습니다.", ChallengeDetailResponse.from(result)));
    }

    @GetMapping("/{id}/ranking")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "limit이 공백뿐이거나 숫자가 아니거나 1~최대값 밖이다")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_FOUND)
    @ApiErrorCode(ErrorCode.NOT_CHALLENGE_MEMBER)
    public ResponseEntity<ApiResponse<ChallengeRankingResponse>> getChallengeRanking(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long id,
            @RequestParam(defaultValue = "" + ChallengeQueryParser.DEFAULT_RANKING_LIMIT) String limit) {

        int parsedLimit = ChallengeQueryParser.rankingLimit(limit);
        ChallengeRankingView result = challengeProfileQueryService.getRanking(id, userId, parsedLimit);
        return ResponseEntity.ok(ApiResponse.ok("챌린지 랭킹이 조회되었습니다.", ChallengeRankingResponse.from(result)));
    }

    @GetMapping("/{challengeId}/members")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_FOUND)
    @ApiErrorCode(ErrorCode.NOT_CHALLENGE_MEMBER)
    public ResponseEntity<ApiResponse<List<ChallengeMemberListItemResponse>>> getChallengeMembers(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long challengeId) {

        ChallengeMembersView view = challengeProfileQueryService.getMembers(challengeId, userId);
        return ResponseEntity.ok(ApiResponse.ok("멤버 목록이 조회되었습니다.", ChallengeMemberListItemResponse.from(view)));
    }

    @PostMapping("/{challengeId}/members")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_FOUND)
    @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "비공개 챌린지")
    @ApiErrorCode(ErrorCode.CHALLENGE_MEMBER_EXPELLED)
    @ApiErrorCode(value = ErrorCode.CHALLENGE_ALREADY_ACTIVE, reason = "이미 시작했거나 종료된 챌린지")
    @ApiErrorCode(ErrorCode.CHALLENGE_ALREADY_JOINED)
    @ApiErrorCode(ErrorCode.CHALLENGE_FULL)
    @ResponseStatus(CREATED)
    public ResponseEntity<ApiResponse<ChallengeMemberResponse>> joinChallenge(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long challengeId) {

        ChallengeMemberResult result = challengeService.joinChallenge(challengeId, userId);
        return ResponseEntity.status(CREATED)
                .body(ApiResponse.ok("챌린지에 참여되었습니다.", ChallengeMemberResponse.from(result)));
    }

    @PostMapping("/{challengeId}/members/me/leave")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED,
            reason = "newLeaderUserId를 보냈는데 요청자가 방장이 아니거나, 대상이 자기 자신이거나, 다른 활성 멤버가 아니다")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_FOUND)
    @ApiErrorCode(ErrorCode.NOT_CHALLENGE_MEMBER)
    public ResponseEntity<ApiResponse<Void>> leaveChallenge(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long challengeId,
            // 본문은 선택이다 — 없으면 자동 승계(가장 이른 참여). 시작 전 · 방장 혼자면 챌린지가 삭제된다.
            @RequestBody(required = false) LeaveChallengeRequest request) {

        Long newLeaderUserId = request == null ? null : request.newLeaderUserId();
        challengeLeaveService.leave(challengeId, userId, newLeaderUserId);
        return ResponseEntity.ok(ApiResponse.ok("챌린지에서 탈퇴되었습니다.", null));
    }

    @PutMapping(value = "/{challengeId}/image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ApiErrorCode(value = ErrorCode.EMPTY_FILE, reason = "image 파트가 없거나 빈 파일")
    @ApiErrorCode(value = ErrorCode.FILE_SIZE_EXCEEDED, reason = "파일 5MB 초과, 또는 multipart 요청 전체 5MB 초과")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_FOUND)
    @ApiErrorCode(value = ErrorCode.NOT_CHALLENGE_MEMBER, reason = "챌린지 멤버가 아니다. 변경 뒤 상세를 다시 읽는 사이 나간 경우 포함")
    @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "방장이 아니다")
    @ApiErrorCode(value = ErrorCode.UNSUPPORTED_IMAGE_TYPE, reason = "jpeg · png · webp가 아니거나 파일 시그니처가 형식과 다르다")
    @ApiErrorCode(value = ErrorCode.FILE_UPLOAD_FAILED, reason = "파일을 읽지 못했거나 저장소 업로드 실패")
    // image가 비어 있으면 EMPTY_FILE(400)로 거절한다. @RequestParam(required = true)로 바꾸면 Spring 예외가 되어
    // 응답이 달라지므로 동작은 두고 명세에만 필수로 적는다(#201). springdoc은 @Parameter(required)를 폼 필드에 반영하지 않는다
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
            mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
            schema = @Schema(type = "object", requiredProperties = "image"),
            schemaProperties = @SchemaProperty(name = "image", schema = @Schema(
                    type = "string", format = "binary",
                    description = "image/jpeg · image/png · image/webp, 최대 5MB"))))
    public ResponseEntity<ApiResponse<ChallengeDetailResponse>> uploadChallengeImage(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long challengeId,
            @RequestParam(value = "image", required = false) MultipartFile image) {

        challengeImageService.upload(toUploadCommand(challengeId, userId, image));
        ChallengeResult result = challengeService.getChallengeDetail(challengeId, userId);
        return ResponseEntity.ok(ApiResponse.ok("챌린지 대표 이미지가 변경되었습니다.", ChallengeDetailResponse.from(result)));
    }

    @DeleteMapping("/{challengeId}/image")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_FOUND)
    @ApiErrorCode(value = ErrorCode.NOT_CHALLENGE_MEMBER, reason = "챌린지 멤버가 아니다. 변경 뒤 상세를 다시 읽는 사이 나간 경우 포함")
    @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "방장이 아니다")
    public ResponseEntity<ApiResponse<ChallengeDetailResponse>> deleteChallengeImage(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long challengeId) {

        challengeImageService.delete(challengeId, userId);
        ChallengeResult result = challengeService.getChallengeDetail(challengeId, userId);
        return ResponseEntity.ok(ApiResponse.ok("챌린지 대표 이미지가 삭제되었습니다.", ChallengeDetailResponse.from(result)));
    }

    private ChallengeImageUploadCommand toUploadCommand(Long challengeId, Long userId, MultipartFile image) {
        if (image == null || image.isEmpty()) {
            throw new BusinessException(ErrorCode.EMPTY_FILE);
        }
        try {
            return new ChallengeImageUploadCommand(
                    challengeId,
                    userId,
                    image.getOriginalFilename(),
                    image.getContentType(),
                    image.getBytes());
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.FILE_UPLOAD_FAILED, "파일을 읽는 중 오류가 발생했습니다.", e);
        }
    }
}
