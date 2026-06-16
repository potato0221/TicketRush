package com.ll.ticketrush.global.exceptions;

import com.ll.ticketrush.global.rsData.RsData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.stream.Collectors;

/**
 * 전역 예외 처리. 모든 예외를 표준 RsData 응답으로 변환한다.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(GlobalException.class)
    public ResponseEntity<RsData<Void>> handleGlobal(GlobalException ex) {
        CodeMsg codeMsg = ex.getCodeMsg();
        RsData<Void> body = new RsData<>(codeMsg.getCode(), ex.getDetail(), null);
        return ResponseEntity.status(body.getStatusCode()).body(body);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<RsData<Void>> handleValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> "%s: %s".formatted(fe.getField(), defaultMessage(fe)))
                .collect(Collectors.joining(", "));
        RsData<Void> body = new RsData<>(CodeMsg.VALIDATION_FAILED.getCode(), detail, null);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<RsData<Void>> handleEtc(Exception ex) {
        log.error("처리되지 않은 예외", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(RsData.fail(CodeMsg.INTERNAL_ERROR));
    }

    private String defaultMessage(FieldError fe) {
        return fe.getDefaultMessage() != null ? fe.getDefaultMessage() : "유효하지 않은 값";
    }
}
