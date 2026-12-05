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
