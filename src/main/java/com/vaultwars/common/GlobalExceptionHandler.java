package com.vaultwars.common;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    public record ApiError(int status, String error, String message, Instant timestamp) {
        static ResponseEntity<ApiError> of(HttpStatus s, String msg) {
            return ResponseEntity.status(s).body(new ApiError(s.value(), s.getReasonPhrase(), msg, Instant.now()));
        }
    }

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ApiError> notFound(NotFoundException e) {
        return ApiError.of(HttpStatus.NOT_FOUND, e.getMessage());                 // 404
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ApiError> conflict(ConflictException e) {
        return ApiError.of(HttpStatus.CONFLICT, e.getMessage());                  // 409
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> badInput(IllegalArgumentException e) {
        return ApiError.of(HttpStatus.BAD_REQUEST, e.getMessage());               // 400
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> validation(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return ApiError.of(HttpStatus.BAD_REQUEST, msg);                           // 400
    }

    @ExceptionHandler(TransferRuleException.class)
    public ResponseEntity<ApiError> ruleBroken(TransferRuleException e) {
        return ApiError.of(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());     // 422
    }

    @ExceptionHandler(AccountFrozenException.class)
    public ResponseEntity<ApiError> frozen(AccountFrozenException e) {
        return ApiError.of(HttpStatus.FORBIDDEN, e.getMessage());                // 403
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiError> concurrentUpdate(ObjectOptimisticLockingFailureException e) {
        return ApiError.of(HttpStatus.CONFLICT, "Account was updated by another transfer, please retry"); // 409
    }

    @ExceptionHandler(UnauthorizedException.class)
    public ResponseEntity<ApiError> unauthorized(UnauthorizedException e) {
        return ApiError.of(HttpStatus.UNAUTHORIZED, e.getMessage());             // 401
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ApiError> forbidden(ForbiddenException e) {
        return ApiError.of(HttpStatus.FORBIDDEN, e.getMessage());                // 403
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> unexpected(Exception e) {
        return ApiError.of(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong"); // 500
    }
}