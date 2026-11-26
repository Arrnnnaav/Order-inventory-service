# Iteration 2 — Reject duplicate productId in order lines

Project: order-inventory-service
Date: 2026-11-26

## Research

Study guide finding (section 5, "Correctness and data integrity"):
"Duplicate product IDs are accepted in lines — hashing and reservation
treat duplicates as separate lines... the fingerprint differs between
`[A x 2, A x 3]` and `[A x 5]`." Confirmed by reading `OrderService.hash()`
and `createOrder()`: neither dedups `request.lines()` by `productId`, so
sending `[{productId:1, qty:2}, {productId:1, qty:3}]` reserves stock
twice (correct total, 5 units) but creates two separate `OrderItem` rows
and a request-hash that differs from an equivalent single-line request —
an idempotency-key retry sent as one combined line would wrongly look
like "a different request," per `replay()`'s hash comparison.

Study guide offered two contract choices: reject duplicates, or normalize
by summing quantities. Picked reject — simpler, no overflow-combination
logic to get right in the same change (that's iteration 3's overflow
work), and it matches the most common real API contract (callers are
expected to send one line per product).

Initially added the check in `OrderController.place()` (HTTP boundary
only). Reconsidered: the study guide's finding is specifically about
`OrderService`'s own `hash()`/`createOrder()` mishandling duplicates, and
`OrderService.place()` is a public method any future caller (another
controller, a batch job, a gRPC endpoint) could invoke directly, bypassing
controller-level validation. Moved the check into the service so every
caller is covered, not just the one that currently exists.

## What changed

- `OrderService.place()`: rejects a request whose `lines()` contains a
  repeated `productId`, before `hash()` is even computed — throws the
  existing `Errors.BadRequest` (already added and mapped to 400 in
  iteration 1).

## Test results

Added `OrderServiceTest.duplicateProductIdInLinesIsRejected` using the
existing `request(Object... productQty)` test helper. Verified it
actually catches the bug: stashed the fix, reran — the new test failed
(1 failure) as expected; restored the fix, reran — passes.

```
./mvnw.cmd test -Dtest=OrderServiceTest  → 11 passed (1 new)
./mvnw.cmd test (full suite)             → 29 passed, 0 failed (was 28)
```

## Left for you (flagged, not guessed)

- The study guide's suggested companion fix — a DB-level
  `UNIQUE(order_id, product_id)` constraint as a backstop against a writer
  that bypasses the service layer entirely — is still open; planned as a
  later iteration alongside the overflow-safe-totals work (same finding
  group in the study guide).
