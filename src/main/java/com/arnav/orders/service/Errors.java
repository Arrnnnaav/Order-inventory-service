package com.arnav.orders.service;

import com.arnav.orders.domain.OrderStatus;
import java.time.Instant;

/** Domain errors, mapped to HTTP statuses in web.ApiExceptionHandler. */
public final class Errors {
    private Errors() {}

    /** Search window where {@code from} is after {@code to}. */
    public static class InvalidRange extends RuntimeException {
        public InvalidRange(Instant from, Instant to) {
            super("from (" + from + ") must not be after to (" + to + ")");
        }
    }

    /** Request-parameter bounds the framework's own binding can't express (blank header, page/size range). */
    public static class BadRequest extends RuntimeException {
        public BadRequest(String message) {
            super(message);
        }
    }

    public static class NotFound extends RuntimeException {
        public NotFound(String what) {
            super(what + " not found");
        }
    }

    public static class InsufficientStock extends RuntimeException {
        public InsufficientStock(Long productId, int requested) {
            super("Not enough stock for product " + productId + " (requested " + requested + ")");
        }
    }

    public static class InvalidTransition extends RuntimeException {
        public InvalidTransition(Long orderId, OrderStatus from, OrderStatus to) {
            super("Order " + orderId + " cannot go from " + from + " to " + to);
        }
    }

    /** Same Idempotency-Key reused for a different request body. */
    public static class IdempotencyConflict extends RuntimeException {
        public IdempotencyConflict(String key) {
            super("Idempotency-Key " + key + " was already used with a different request");
        }
    }

    /** The product a cancelled order reserved stock from no longer exists. */
    public static class StockReleaseFailed extends RuntimeException {
        public StockReleaseFailed(Long orderId, Long productId) {
            super("Order " + orderId + ": could not release stock to product " + productId
                    + " (the product row no longer exists)");
        }
    }
}
