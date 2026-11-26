# Iteration 4 — PAID is now terminal; cancelling a paid order is rejected

Project: order-inventory-service
Date: 2026-11-26

## Research

Study guide finding, item 3 in "Suggested order to remediate": "Correct
paid-order cancellation semantics before integrating payment." The
underlying finding: "Canceling a paid order restocks without refund —
inventory and payment state would diverge if real payment were added,"
with an explicit recommended fix: "Until refund exists, reject
cancellation of paid orders."

Confirmed the current behavior in `OrderStatus.allowedNext()`: `PAID ->
CANCELLED` was allowed, and `OrderService.transition()` released reserved
stock on any transition to `CANCELLED`, including from `PAID` — so
cancelling a paid order silently returned the stock to inventory with no
payment reversal of any kind, since no payment provider exists yet to
reverse. This is exactly the real correctness gap the study guide names,
not a hypothetical.

## What changed

- `OrderStatus.java`: removed `CANCELLED` from `PAID`'s allowed
  transitions. Both `PAID` and `CANCELLED` are now terminal. Rewrote the
  class javadoc's state diagram and rationale.
- `OrderService.cancel()`: javadoc updated to say only `PLACED` can be
  cancelled. No code change needed beyond the state machine — the
  existing `if (!from.canTransitionTo(to))` guard in `transition()`
  already rejects it; cancelling a `PAID` order now returns the existing
  409 `invalid_transition` the same way cancelling an already-`CANCELLED`
  order does.
- `README.md` and `docs/PROJECT_STUDY_GUIDE.md`: updated the two places
  that described the old behavior as current (the cancel endpoint table
  row, the "Not built" section, and the "Pay and cancel" narrative), and
  marked the corresponding finding row in the study guide's findings table
  as addressed with today's date rather than deleting the record of what
  was found.

## Test results

- `OrderStatusTest`: flipped `"PAID, CANCELLED, true"` → `false` in the
  parameterized transition table; added `paidIsTerminal()` (mirrors the
  existing `cancelledIsTerminal()`).
- `OrderServiceTest`: added `paidOrderCannotBeCancelledAndStockIsNotReleased`
  — asserts `cancel()` on a `PAID` order throws `InvalidTransition` and
  that `products.release()` is never called.

Verified both actually catch the bug: stashed just the `OrderStatus.java`
change, reran — 3 real failures (the two state-table assertions plus the
new service test, which found stock *was* released). Restored, reran —
all pass.

```
./mvnw.cmd test (full suite)  → 32 passed, 0 failed (was 30)
```

## Left for you (flagged, not guessed)

- When real payment/refunds are eventually added, this restriction should
  be revisited deliberately (model a refund state, don't just re-allow
  the old transition) — the study guide's own remaining recommendation
  under this finding, not addressed here on purpose since no payment
  provider exists to design against yet.
