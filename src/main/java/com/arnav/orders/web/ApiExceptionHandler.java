package com.arnav.orders.web;

import com.arnav.orders.service.Errors;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** One place that decides which domain error becomes which HTTP status. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static ResponseEntity<Dtos.ErrorResponse> body(HttpStatus status, String error, String message) {
        return ResponseEntity.status(status).body(new Dtos.ErrorResponse(error, message));
    }

    @ExceptionHandler(Errors.NotFound.class)
    ResponseEntity<Dtos.ErrorResponse> notFound(Errors.NotFound e) {
        return body(HttpStatus.NOT_FOUND, "not_found", e.getMessage());
    }

    @ExceptionHandler(Errors.InsufficientStock.class)
    ResponseEntity<Dtos.ErrorResponse> outOfStock(Errors.InsufficientStock e) {
        return body(HttpStatus.CONFLICT, "insufficient_stock", e.getMessage());
    }

    @ExceptionHandler(Errors.InvalidTransition.class)
    ResponseEntity<Dtos.ErrorResponse> badTransition(Errors.InvalidTransition e) {
        return body(HttpStatus.CONFLICT, "invalid_transition", e.getMessage());
    }

    @ExceptionHandler(Errors.IdempotencyConflict.class)
    ResponseEntity<Dtos.ErrorResponse> keyReused(Errors.IdempotencyConflict e) {
        return body(HttpStatus.UNPROCESSABLE_ENTITY, "idempotency_key_reused", e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Dtos.ErrorResponse> invalid(MethodArgumentNotValidException e) {
        String detail = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + " " + f.getDefaultMessage()).collect(Collectors.joining("; "));
        return body(HttpStatus.BAD_REQUEST, "validation_failed", detail);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<Dtos.ErrorResponse> missingHeader(MissingRequestHeaderException e) {
        return body(HttpStatus.BAD_REQUEST, "missing_header", e.getHeaderName() + " header is required");
    }

    @ExceptionHandler(Errors.InvalidRange.class)
    ResponseEntity<Dtos.ErrorResponse> invalidRange(Errors.InvalidRange e) {
        return body(HttpStatus.BAD_REQUEST, "invalid_range", e.getMessage());
    }

    @ExceptionHandler(Errors.BadRequest.class)
    ResponseEntity<Dtos.ErrorResponse> badRequest(Errors.BadRequest e) {
        return body(HttpStatus.BAD_REQUEST, "validation_failed", e.getMessage());
    }

    @ExceptionHandler(Errors.StockReleaseFailed.class)
    ResponseEntity<Dtos.ErrorResponse> stockReleaseFailed(Errors.StockReleaseFailed e) {
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "stock_release_failed", e.getMessage());
    }

    /**
     * One unqualified "conflict" used to cover every unique/check-constraint
     * violation that reaches here -- including a duplicate SKU on product
     * creation, which deserves its own clear error rather than a generic
     * one. Postgres's own error detail always names the offending column
     * (e.g. {@code Key (sku)=(...) already exists}), so matching on that is
     * reliable without hardcoding a guessed constraint name.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Dtos.ErrorResponse> integrity(DataIntegrityViolationException e) {
        String detail = rootMessage(e);
        if (detail.contains("(sku)")) {
            return body(HttpStatus.CONFLICT, "duplicate_sku", "A product with this SKU already exists");
        }
        return body(HttpStatus.CONFLICT, "conflict", "The request conflicts with existing data");
    }

    private static String rootMessage(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage() == null ? "" : root.getMessage();
    }
}
