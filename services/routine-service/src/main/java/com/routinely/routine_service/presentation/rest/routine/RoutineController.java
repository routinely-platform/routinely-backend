package com.routinely.routine_service.presentation.rest.routine;

import com.routinely.core.constant.HeaderConstants;
import com.routinely.core.response.ApiResponse;
import com.routinely.web.query.QueryBinders;
import com.routinely.routine_service.application.routine.RoutineService;
import com.routinely.routine_service.application.routine.dto.RoutineResult;
import com.routinely.routine_service.presentation.rest.routine.dto.RoutineDto;
import com.routinely.routine_service.presentation.rest.routine.dto.request.RoutineQuery;
import com.routinely.routine_service.presentation.rest.routine.dto.request.StartRoutineRequest;
import com.routinely.routine_service.presentation.rest.routine.dto.response.RoutineResponse;
import jakarta.validation.Valid;
import java.util.List;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;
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
    public ResponseEntity<ApiResponse<RoutineResponse>> startRoutine(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @RequestBody @Valid StartRoutineRequest request) {

        RoutineResult result = routineService.start(request.toCommand(userId));
        return ResponseEntity.status(CREATED)
                .body(ApiResponse.ok("루틴이 시작되었습니다.", RoutineResponse.from(result)));
    }

    @InitBinder("routineQuery")
    void bindRoutineQuery(WebDataBinder binder) {
        QueryBinders.restrict(binder, RoutineQuery.FIELDS);
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<RoutineResponse>>> getMyRoutines(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @Valid @ModelAttribute("routineQuery") @ParameterObject RoutineQuery query) {

        List<RoutineResponse> response = routineService.getMyRoutines(
                        userId, query.isActiveValue(), query.challengeIdValue())
                .stream()
                .map(RoutineResponse::from)
                .toList();

        return ResponseEntity.ok(ApiResponse.ok("루틴 목록이 조회되었습니다.", response));
    }

    @PatchMapping("/{routineId}")
    public ResponseEntity<ApiResponse<RoutineResponse>> updateRoutine(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long routineId,
            @RequestBody @Valid RoutineDto.UpdateRequest request) {
        return ResponseEntity.ok(ApiResponse.ok("루틴이 수정되었습니다.",
                RoutineResponse.from(routineService.update(routineId, userId, request.toCommand()))));
    }

    @DeleteMapping("/{routineId}")
    public ResponseEntity<ApiResponse<Void>> stopRoutine(
            @RequestHeader(HeaderConstants.USER_ID) Long userId,
            @PathVariable Long routineId) {

        routineService.stop(routineId, userId);
        return ResponseEntity.ok(ApiResponse.ok("루틴이 중단되었습니다.", null));
    }
}
