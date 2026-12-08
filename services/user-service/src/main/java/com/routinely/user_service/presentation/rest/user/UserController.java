package com.routinely.user_service.presentation.rest.user;

import com.routinely.core.constant.HeaderConstants;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.response.ApiResponse;
import com.routinely.user_service.application.user.ProfileImageService;
import com.routinely.user_service.application.user.UserService;
import com.routinely.user_service.application.user.dto.ProfileImageUploadCommand;
import com.routinely.user_service.application.user.dto.ProfileResult;
import com.routinely.user_service.presentation.rest.user.dto.request.UpdateProfileRequest;
import com.routinely.user_service.presentation.rest.user.dto.response.ProfileResponse;
import com.routinely.web.openapi.ApiErrorCode;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.SchemaProperty;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {

    private final UserService userService;
    private final ProfileImageService profileImageService;

    public UserController(UserService userService, ProfileImageService profileImageService) {
        this.userService = userService;
        this.profileImageService = profileImageService;
    }

    @GetMapping("/me")
    @ApiErrorCode(value = ErrorCode.USER_NOT_FOUND, reason = "탈퇴한 사용자의 토큰")
    public ResponseEntity<ApiResponse<ProfileResponse>> getMyProfile(
            @RequestHeader(HeaderConstants.USER_ID) Long userId) {

        ProfileResult result = userService.getMyProfile(userId);
        return ResponseEntity.ok(ApiResponse.ok("사용자 정보가 조회되었습니다.", ProfileResponse.from(result)));
    }

    @PatchMapping("/me")
    @ApiErrorCode(value = ErrorCode.USER_NOT_FOUND, reason = "탈퇴한 사용자의 토큰")
    @ApiErrorCode(value = ErrorCode.NICKNAME_CHANGE_COOLDOWN_ACTIVE,
            reason = "닉네임을 바꾼 지 쿨다운 기간이 지나지 않았다. data에 남은 일수와 변경 가능 시각")
    @ApiErrorCode(value = ErrorCode.NICKNAME_ALREADY_EXISTS, reason = "이미 쓰는 닉네임. 동시 변경 경합 포함")
    public ResponseEntity<ApiResponse<ProfileResponse>> updateProfile(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestBody @Valid UpdateProfileRequest request) {

        ProfileResult result = userService.updateProfile(request.toCommand(userId));
        return ResponseEntity.ok(ApiResponse.ok("사용자 정보 변경이 완료되었습니다.", ProfileResponse.from(result)));
    }

    @DeleteMapping("/me")
    @ApiErrorCode(value = ErrorCode.USER_NOT_FOUND, reason = "탈퇴한 사용자의 토큰")
    public ResponseEntity<ApiResponse<Void>> withdraw(
            @RequestHeader(HeaderConstants.USER_ID) Long userId) {

        userService.withdraw(userId);
        return ResponseEntity.ok(ApiResponse.ok("회원 탈퇴가 완료되었습니다."));
    }

    @PutMapping(value = "/me/profile-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ApiErrorCode(value = ErrorCode.EMPTY_FILE, reason = "image 파트가 없거나 빈 파일")
    @ApiErrorCode(value = ErrorCode.FILE_SIZE_EXCEEDED, reason = "파일 5MB 초과, 또는 multipart 요청 전체 5MB 초과")
    @ApiErrorCode(value = ErrorCode.UNSUPPORTED_IMAGE_TYPE, reason = "jpeg · png · webp가 아니거나 파일 시그니처가 형식과 다르다")
    @ApiErrorCode(value = ErrorCode.USER_NOT_FOUND, reason = "탈퇴한 사용자의 토큰")
    @ApiErrorCode(value = ErrorCode.FILE_UPLOAD_FAILED, reason = "파일을 읽지 못했거나 저장소 업로드 실패")
    // image가 비어 있으면 EMPTY_FILE(400)로 거절한다. @RequestParam(required = true)로 바꾸면 Spring 예외가 되어
    // 응답이 달라지므로 동작은 두고 명세에만 필수로 적는다(#201). springdoc은 @Parameter(required)를 폼 필드에 반영하지 않는다
    @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
            mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
            schema = @Schema(type = "object", requiredProperties = "image"),
            schemaProperties = @SchemaProperty(name = "image", schema = @Schema(
                    type = "string", format = "binary",
                    description = "image/jpeg · image/png · image/webp, 최대 5MB"))))
    public ResponseEntity<ApiResponse<ProfileResponse>> uploadProfileImage(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestParam(value = "image", required = false) MultipartFile image) {

        profileImageService.upload(toUploadCommand(userId, image));
        ProfileResult result = userService.getMyProfile(userId);
        return ResponseEntity.ok(ApiResponse.ok("프로필 이미지가 변경되었습니다.", ProfileResponse.from(result)));
    }

    @DeleteMapping("/me/profile-image")
    @ApiErrorCode(value = ErrorCode.USER_NOT_FOUND, reason = "탈퇴한 사용자의 토큰")
    public ResponseEntity<ApiResponse<ProfileResponse>> deleteProfileImage(
            @RequestHeader(HeaderConstants.USER_ID) Long userId) {

        profileImageService.delete(userId);
        ProfileResult result = userService.getMyProfile(userId);
        return ResponseEntity.ok(ApiResponse.ok("프로필 이미지가 삭제되었습니다.", ProfileResponse.from(result)));
    }

    private ProfileImageUploadCommand toUploadCommand(Long userId, MultipartFile image) {
        if (image == null || image.isEmpty()) {
            throw new BusinessException(ErrorCode.EMPTY_FILE);
        }
        try {
            return new ProfileImageUploadCommand(
                    userId,
                    image.getOriginalFilename(),
                    image.getContentType(),
                    image.getBytes());
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.FILE_UPLOAD_FAILED, "파일을 읽는 중 오류가 발생했습니다.", e);
        }
    }
}
