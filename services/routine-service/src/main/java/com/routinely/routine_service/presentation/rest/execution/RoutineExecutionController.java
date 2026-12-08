package com.routinely.routine_service.presentation.rest.execution;

import com.routinely.core.constant.HeaderConstants;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.response.ApiResponse;
import com.routinely.routine_service.application.execution.RoutineExecutionCompletionService;
import com.routinely.routine_service.application.execution.RoutineExecutionService;
import com.routinely.routine_service.application.execution.dto.CompleteExecutionCommand;
import com.routinely.routine_service.application.execution.dto.ExecutionCompleteResult;
import com.routinely.routine_service.domain.execution.ExecutionStatus;
import com.routinely.routine_service.presentation.rest.execution.dto.ExecutionDto;
import com.routinely.routine_service.presentation.rest.execution.dto.response.ExecutionCompleteResponse;
import com.routinely.routine_service.presentation.rest.execution.dto.response.ExecutionResponse;
import com.routinely.web.openapi.ApiErrorCode;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import static com.routinely.core.exception.ErrorCode.VALIDATION_FAILED;

/**
 * 루틴 실행 기록 API (#57, sparse 저장).
 *
 * <p>완료/완료 취소는 루틴에 종속된 하루짜리 자원이라 {@code /api/v1/routines/{routineId}/executions}
 * 아래에 두고, 여러 루틴을 가로지르는 조회는 {@code /api/v1/routine-executions}로 분리한다.
 */
@RestController
public class RoutineExecutionController {

    private final RoutineExecutionCompletionService completionService;
    private final RoutineExecutionService routineExecutionService;

    public RoutineExecutionController(RoutineExecutionCompletionService completionService,
                                      RoutineExecutionService routineExecutionService) {
        this.completionService = completionService;
        this.routineExecutionService = routineExecutionService;
    }

    @PostMapping(value = "/api/v1/routines/{routineId}/executions/{date}/complete",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "date가 공백뿐이거나 YYYY-MM-DD가 아니다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "메모가 500자를 넘는다")
    @ApiErrorCode(value = ErrorCode.FILE_SIZE_EXCEEDED, reason = "사진이 5MB를 넘거나, multipart 요청 전체가 6MB를 넘는다")
    @ApiErrorCode(value = ErrorCode.EMPTY_FILE, reason = "빈 사진 파일")
    @ApiErrorCode(value = ErrorCode.UNSUPPORTED_IMAGE_TYPE, reason = "사진이 jpeg · png · webp가 아니거나 파일 시그니처가 형식과 다르다")
    @ApiErrorCode(value = ErrorCode.FILE_UPLOAD_FAILED, reason = "사진을 읽지 못했거나 저장소 업로드 실패")
    @ApiErrorCode(value = ErrorCode.SERVICE_UNAVAILABLE, reason = "챌린지 루틴인데 challenge-service에 확인할 수 없다(Fail Closed). 실제 문구는 다시 인증할 수 있는 기간을 알려 준다")
    @ApiErrorCode(value = ErrorCode.CHALLENGE_NOT_FOUND, reason = "챌린지 루틴이 가리키는 챌린지가 없다")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_STARTED)
    @ApiErrorCode(ErrorCode.CHALLENGE_ALREADY_ENDED)
    @ApiErrorCode(value = ErrorCode.NOT_CHALLENGE_MEMBER, reason = "챌린지에서 나갔거나 강퇴됐다")
    @ApiErrorCode(value = ErrorCode.ROUTINE_NOT_FOUND, reason = "없거나 본인의 루틴이 아니다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "아직 오지 않은 날짜")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "중단한 루틴")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "루틴 수행 기간 밖의 날짜")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "수행 요일이 아니다")
    @ApiErrorCode(value = ErrorCode.EXECUTION_BACKFILL_WINDOW_EXCEEDED, reason = "챌린지 루틴의 지난 날짜가 백필 기간을 넘었다")
    @ApiErrorCode(value = ErrorCode.EXECUTION_ALREADY_COMPLETED, reason = "그 날짜에 이미 완료했다. 동시 요청 경합 포함")
    public ResponseEntity<ApiResponse<ExecutionCompleteResponse>> completeExecution(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long routineId,
            @PathVariable String date,
            @RequestParam(value = "photo", required = false) @Nullable MultipartFile photo,
            @RequestParam(value = "memo", required = false) @Nullable String memo) {

        LocalDate scheduledDate = parseRequiredDate(date);
        CompleteExecutionCommand command = toCommand(routineId, userId, scheduledDate, photo, memo);
        new ExecutionInputValidator().validate(command);
        ExecutionCompleteResult result = completionService.complete(command);
        return ResponseEntity.ok(
                ApiResponse.ok("루틴이 완료 처리되었습니다.", ExecutionCompleteResponse.from(result)));
    }

    @PostMapping("/api/v1/routine-executions/bulk-complete")
    // 한 건이라도 실패하면 전체를 되돌리고 그 한 건의 오류로 응답한다
    @ApiErrorCode(value = ErrorCode.SERVICE_UNAVAILABLE, reason = "챌린지 루틴인데 challenge-service에 확인할 수 없다(Fail Closed). 실제 문구는 다시 인증할 수 있는 기간을 알려 준다")
    @ApiErrorCode(value = ErrorCode.CHALLENGE_NOT_FOUND, reason = "챌린지 루틴이 가리키는 챌린지가 없다")
    @ApiErrorCode(ErrorCode.CHALLENGE_NOT_STARTED)
    @ApiErrorCode(ErrorCode.CHALLENGE_ALREADY_ENDED)
    @ApiErrorCode(value = ErrorCode.NOT_CHALLENGE_MEMBER, reason = "챌린지에서 나갔거나 강퇴됐다")
    @ApiErrorCode(value = ErrorCode.ROUTINE_NOT_FOUND, reason = "없거나 본인의 루틴이 아니다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "아직 오지 않은 날짜")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "중단한 루틴")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "루틴 수행 기간 밖의 날짜")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "수행 요일이 아니다")
    @ApiErrorCode(value = ErrorCode.EXECUTION_BACKFILL_WINDOW_EXCEEDED, reason = "챌린지 루틴의 지난 날짜가 백필 기간을 넘었다")
    @ApiErrorCode(value = ErrorCode.EXECUTION_ALREADY_COMPLETED, reason = "그 날짜에 이미 완료했다. 동시 요청 경합 포함")
    public ResponseEntity<ApiResponse<ExecutionDto.BulkCompleteResponse>> bulkComplete(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestBody @Valid
            ExecutionDto.BulkCompleteRequest request) {
        var results = completionService.bulkComplete(userId, request.getScheduledDate(), request.getRoutineIds())
                .stream().map(ExecutionCompleteResponse::from).toList();
        return ResponseEntity.ok(ApiResponse.ok("루틴이 완료 처리되었습니다.",
                ExecutionDto.BulkCompleteResponse.builder()
                        .createdCount(results.size()).executions(results).build()));
    }

    @DeleteMapping("/api/v1/routines/{routineId}/executions/{date}/complete")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "date가 공백뿐이거나 YYYY-MM-DD가 아니다")
    @ApiErrorCode(value = ErrorCode.ROUTINE_NOT_FOUND, reason = "없거나 본인의 루틴이 아니다")
    @ApiErrorCode(value = ErrorCode.EXECUTION_NOT_FOUND, reason = "그 날짜에 완료 기록이 없다")
    public ResponseEntity<ApiResponse<ExecutionCompleteResponse>> cancelExecutionComplete(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long routineId,
            @PathVariable String date) {

        LocalDate scheduledDate = parseRequiredDate(date);
        ExecutionCompleteResult result =
                routineExecutionService.cancelComplete(routineId, userId, scheduledDate);
        return ResponseEntity.ok(
                ApiResponse.ok("루틴 완료가 취소되었습니다.", ExecutionCompleteResponse.from(result)));
    }

    @GetMapping("/api/v1/routine-executions")
    // 검사 순서와 문구는 ExecutionQueryParser · api-spec "실행 기록 조회" 표. 첫 오류 하나만 낸다
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "date와 startDate · endDate를 함께 보냈다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "날짜가 YYYY-MM-DD가 아니다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "기간이 완결되지 않았거나(date 또는 startDate · endDate 둘 다 필요), 순서가 거꾸로거나, 366일을 넘는다")
    @ApiErrorCode(value = ErrorCode.VALIDATION_FAILED, reason = "routineId가 숫자가 아니거나 status가 허용 값이 아니다")
    public ResponseEntity<ApiResponse<List<ExecutionResponse>>> getMyExecutions(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestParam(required = false) @Nullable String date,
            @RequestParam(required = false) @Nullable String startDate,
            @RequestParam(required = false) @Nullable String endDate,
            @RequestParam(required = false) @Nullable String routineId,
            // 필터는 저장 상태 집합만 받는다 — 응답에만 나오는 UNRECORDED는 400(#221 결정 1-c · 1-d)
            @Parameter(description = "이 상태의 행만 돌려준다. UNRECORDED는 필터로 받지 않는다",
                    schema = @Schema(implementation = ExecutionStatus.class))
            @RequestParam(required = false) @Nullable String status) {

        ExecutionQueryParser.Query query = ExecutionQueryParser.parse(date, startDate, endDate, routineId, status);

        List<ExecutionResponse> response = routineExecutionService.getMyExecutions(
                        userId,
                        query.routineId(),
                        query.status(),
                        query.startDate(),
                        query.endDate())
                .stream()
                .map(ExecutionResponse::from)
                .toList();

        return ResponseEntity.ok(ApiResponse.ok("루틴 실행 기록이 조회되었습니다.", response));
    }

    private CompleteExecutionCommand toCommand(Long routineId, Long userId, LocalDate scheduledDate,
                                               @Nullable MultipartFile photo, @Nullable String memo) {
        if (photo == null) {
            return new CompleteExecutionCommand(routineId, userId, scheduledDate, null, null, null, memo);
        }
        if (photo.getSize() > 5L * 1024 * 1024) {
            throw new BusinessException(ErrorCode.FILE_SIZE_EXCEEDED);
        }
        if (photo.isEmpty()) {
            throw new BusinessException(ErrorCode.EMPTY_FILE);
        }
        try {
            return new CompleteExecutionCommand(
                    routineId,
                    userId,
                    scheduledDate,
                    photo.getOriginalFilename(),
                    photo.getContentType(),
                    photo.getBytes(),
                    memo);
        } catch (IOException e) {
            throw new BusinessException(ErrorCode.FILE_UPLOAD_FAILED, "파일을 읽는 중 오류가 발생했습니다.", e);
        }
    }

    private LocalDate parseRequiredDate(String value) {
        LocalDate parsed = ExecutionQueryParser.parseDate(value, "date");
        if (parsed == null) {
            throw new BusinessException(VALIDATION_FAILED, "date는 필수입니다.");
        }
        return parsed;
    }
}
