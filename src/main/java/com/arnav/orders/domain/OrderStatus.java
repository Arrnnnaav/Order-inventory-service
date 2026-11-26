package com.arnav.orders.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Order lifecycle. The allowed transitions live here, in one place, so the
 * service cannot skip a state by accident:
 *
 * <pre>
 *   PLACED --> PAID
 *      \--> CANCELLED
 * </pre>
 *
 * PAID and CANCELLED are both terminal. A paid order used to be cancellable
 * (returning stock with no refund modeled) -- removed 2026-11-26: with no
 * payment provider or refund flow wired up, letting inventory and payment
 * state diverge like that is a real correctness gap, not a convenience.
 * Reject cancelling a paid order until refunds exist (study guide finding,
 * "Correctness and data integrity").
 */
public enum OrderStatus {
    PLACED, PAID, CANCELLED;

    private Set<OrderStatus> allowedNext() {
        return switch (this) {
            case PLACED -> EnumSet.of(PAID, CANCELLED);
            case PAID -> EnumSet.noneOf(OrderStatus.class);
            case CANCELLED -> EnumSet.noneOf(OrderStatus.class);
        };
    }

    public boolean canTransitionTo(OrderStatus next) {
        return allowedNext().contains(next);
    }
}
