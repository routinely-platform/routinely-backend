package com.routinely.routine_service.presentation.rest.routine;

import com.routinely.core.constant.HeaderConstants;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.response.ApiResponse;
import com.routinely.routine_service.application.routine.RoutineService;
import com.routinely.routine_service.application.routine.dto.RoutineResult;
import com.routinely.routine_service.presentation.rest.routine.dto.RoutineDto;
import com.routinely.routine_service.presentation.rest.routine.dto.request.StartRoutineRequest;
import com.routinely.routine_service.presentation.rest.routine.dto.response.RoutineResponse;
import com.routinely.web.openapi.ApiErrorCode;
import jakarta.validation.Valid;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;
import static com.routinely.core.exception.ErrorCode.VALIDATION_FAILED;
import static org.springframework.http.HttpStatus.CREATED;

@RestController
@RequestMapping("/api/v1/routines")
public class RoutineController {

    private final RoutineService routineService;

    public RoutineController(RoutineService routineService) {
        this.routineService = routineService;
    }

    @PostMapping
    @ResponseStatus(CREATED) // 명세에 201을 적는다(springdoc은 ResponseEntity.status를 읽지 못한다)
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "직접 입력한 카테고리 코드가 없거나 비활성")
    @ApiErrorCode(value = ErrorCode.ROUTINE_TEMPLATE_NOT_FOUND, reason = "템플릿으로 시작할 때, 템플릿이 없거나 소프트 삭제됐다")
    @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "본인의 템플릿이 아니다")
    public ResponseEntity<ApiResponse<RoutineResponse>> startRoutine(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestBody @Valid StartRoutineRequest request) {

        RoutineResult result = routineService.start(request.toCommand(userId));
        return ResponseEntity.status(CREATED)
                .body(ApiResponse.ok("루틴이 시작되었습니다.", RoutineResponse.from(result)));
    }

    @GetMapping
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "isActive가 true · false가 아니다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "challengeId가 숫자가 아니다")
    public ResponseEntity<ApiResponse<List<RoutineResponse>>> getMyRoutines(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestParam(required = false) @Nullable String isActive,
            @RequestParam(required = false) @Nullable String challengeId) {

        List<RoutineResponse> response = routineService.getMyRoutines(
                        userId, parseBoolean(isActive), parseLong(challengeId, "challengeId"))
                .stream()
                .map(RoutineResponse::from)
                .toList();

        return ResponseEntity.ok(ApiResponse.ok("루틴 목록이 조회되었습니다.", response));
    }

    @PatchMapping("/{routineId}")
    @ApiErrorCode(value = ErrorCode.ROUTINE_NOT_FOUND, reason = "없거나 본인의 루틴이 아니다")
    @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "챌린지 루틴의 정의 · 기간을 바꾸려 한다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "완료 기록이 있는 루틴의 주기 · 시작일을 바꾸려 한다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "없거나 비활성인 카테고리 코드")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "종료일이 시작일 이전이거나 시작일 포함 366일을 넘는다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "종료일이 마지막 완료일보다 빠르다")
    public ResponseEntity<ApiResponse<RoutineResponse>> updateRoutine(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long routineId,
            @RequestBody @Valid RoutineDto.UpdateRequest request) {
        return ResponseEntity.ok(ApiResponse.ok("루틴이 수정되었습니다.",
                RoutineResponse.from(routineService.update(routineId, userId, request.toCommand()))));
    }

    @DeleteMapping("/{routineId}")
    @ApiErrorCode(value = ErrorCode.ROUTINE_NOT_FOUND, reason = "없거나 본인의 루틴이 아니다")
    @ApiErrorCode(value = ErrorCode.FORBIDDEN, reason = "챌린지 루틴은 중단하지 않고 챌린지에서 탈퇴한다")
    public ResponseEntity<ApiResponse<Void>> stopRoutine(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long routineId) {

        routineService.stop(routineId, userId);
        return ResponseEntity.ok(ApiResponse.ok("루틴이 중단되었습니다.", null));
    }

    private @Nullable Boolean parseBoolean(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }
        if (trimmed.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }
        throw new BusinessException(VALIDATION_FAILED, "isActive는 true 또는 false여야 합니다.");
    }

    private @Nullable Long parseLong(@Nullable String value, String parameterName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(VALIDATION_FAILED, "%s는 숫자여야 합니다.".formatted(parameterName));
        }
    }
}
