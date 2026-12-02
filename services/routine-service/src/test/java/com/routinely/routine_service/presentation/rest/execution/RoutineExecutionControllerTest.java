package com.routinely.routine_service.presentation.rest.execution;

import java.io.IOException;
import com.routinely.core.exception.BusinessException;
import com.routinely.core.exception.ErrorCode;
import com.routinely.core.response.ApiResponse;
import com.routinely.routine_service.application.execution.RoutineExecutionCompletionService;
import com.routinely.routine_service.application.execution.RoutineExecutionService;
import com.routinely.routine_service.application.execution.dto.ExecutionCompleteResult;
import com.routinely.routine_service.domain.execution.ExecutionStatus;
import com.routinely.routine_service.presentation.rest.execution.dto.response.ExecutionCompleteResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("RoutineExecutionController")
class RoutineExecutionControllerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 7, 24);

    private final RoutineExecutionCompletionService completionService = mock(RoutineExecutionCompletionService.class);
    private final RoutineExecutionService service = mock(RoutineExecutionService.class);
    private final RoutineExecutionController controller = new RoutineExecutionController(completionService, service);

    private static ExecutionCompleteResult completeResult() {
        return new ExecutionCompleteResult(500L, 100L, TODAY, ExecutionStatus.COMPLETED,
                LocalDateTime.of(TODAY, java.time.LocalTime.NOON), "https://cdn/p.jpg", 700L);
    }

    @Test
    @DisplayName("완료처리하면_200과완료메시지를반환한다")
    void completeExecution_returnsOk() {
        when(completionService.complete(any())).thenReturn(completeResult());

        ResponseEntity<ApiResponse<ExecutionCompleteResponse>> response =
                controller.completeExecution(1L, 100L, "2026-07-24", null, "메모");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().getMessage()).isEqualTo("루틴이 완료 처리되었습니다.");
        assertThat(response.getBody().getData().status()).isEqualTo("COMPLETED");
        assertThat(response.getBody().getData().scheduledDate()).isEqualTo(TODAY);
    }

    @Test
    @DisplayName("사진을함께보내면_바이트를커맨드에담아서비스에위임한다")
    void completeExecution_withPhoto_delegates() {
        when(completionService.complete(any())).thenReturn(completeResult());
        MockMultipartFile photo = new MockMultipartFile(
                "photo", "p.jpg", "image/jpeg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});

        controller.completeExecution(1L, 100L, "2026-07-24", photo, null);

        verify(completionService).complete(any());
    }

    @Test
    @DisplayName("날짜형식이잘못되면_검증예외를던지고_서비스를호출하지않는다")
    void completeExecution_invalidDate_throws() {
        assertThatThrownBy(() -> controller.completeExecution(1L, 100L, "not-a-date", null, null))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        verify(completionService, never()).complete(any());
    }

    @Test
    @DisplayName("빈사진파일이면_EMPTY_FILE예외를던진다")
    void completeExecution_emptyPhoto_throws() {
        MockMultipartFile empty = new MockMultipartFile("photo", "p.jpg", "image/jpeg", new byte[0]);

        assertThatThrownBy(() -> controller.completeExecution(1L, 100L, "2026-07-24", empty, null))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EMPTY_FILE));
        verify(completionService, never()).complete(any());
    }

    @Test
    @DisplayName("완료취소하면_200과취소메시지를반환한다")
    void cancelExecution_returnsOk() {
        when(service.cancelComplete(100L, 1L, TODAY))
                .thenReturn(ExecutionCompleteResult.cancelled(100L, TODAY));

        ResponseEntity<ApiResponse<ExecutionCompleteResponse>> response =
                controller.cancelExecutionComplete(1L, 100L, "2026-07-24");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().getMessage()).isEqualTo("루틴 완료가 취소되었습니다.");
        assertThat(response.getBody().getData().status()).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("사진을읽지못하면_FILE_UPLOAD_FAILED와고정문구로던지고_원인을보존한다")
    void completeExecution_unreadablePhoto_throwsFileUploadFailed() {
        IOException cause = new IOException("stream closed");

        assertThatThrownBy(() -> controller.completeExecution(1L, 100L, "2026-07-24", unreadableFile("photo", cause), null))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FILE_UPLOAD_FAILED))
                .hasMessage("파일을 읽는 중 오류가 발생했습니다.")
                .hasCauseReference(cause);
        verify(completionService, never()).complete(any());
    }

    // getBytes()에서 IOException을 던지는 multipart — 비어 있지 않아야 빈 파일 검사를 지나 읽기 단계까지 간다
    private static MockMultipartFile unreadableFile(String name, IOException cause) {
        return new MockMultipartFile(name, "p.jpg", "image/jpeg", new byte[]{1, 2, 3}) {
            @Override
            public byte[] getBytes() throws IOException {
                throw cause;
            }
        };
    }
}
