# Iteration 5 — Fail loudly, not silently, when stock release can't happen

Project: order-inventory-service
Date: 2026-11-26

## Research

Study guide finding: "`release` has no explicit upper bound or
affected-row handling | A missing product row or corrupted data can make
restoration a no-op." Confirmed: `OrderService.transition()`'s cancel
branch called `products.release(i.getProductId(), i.getQuantity())` and
threw the result away. If a product row no longer exists (deleted
directly in the DB, or any other reason the `UPDATE` affects 0 rows), the
cancellation would still commit, the order would end up `CANCELLED`, and
the stock would just... not come back. Silent data loss.

## What changed

- `OrderService.transition()`'s cancel branch now checks `release()`'s
  affected-row count; `0` throws `Errors.StockReleaseFailed` with the
  order and product id. This happens inside the still-open transaction,
  so the whole cancellation (including the status flip to `CANCELLED`
  that already ran) rolls back — a cancel that can't actually restore
  stock does not get to half-succeed.
- `Errors.StockReleaseFailed` + `ApiExceptionHandler` mapping to 500
  `stock_release_failed` (this is a server-side data-integrity failure,
  not a client mistake, so 500 is the honest status — a 404 would wrongly
  suggest the *order* wasn't found).

## Test results

Added `OrderServiceTest.cancelFailsLoudlyWhenAProductRowIsGone`
(`products.release()` stubbed to return `0`). Verified it catches the
bug: stashed the fix, reran — failed as expected (cancellation silently
succeeded instead of throwing); restored, reran.

Restoring the fix also exposed a real gap in an *existing* test,
`cancelReturnsReservedStockAndPayDoesNot` — it never stubbed
`products.release()`'s return value, so Mockito's default (`0` for an
unstubbed `int`-returning method) now tripped the new check even though
that test's whole point is a normal, successful cancel. Fixed by stubbing
`release()` to return `1` there — the correct, realistic mock setup that
the old code's ignored-return-value let slide unnoticed.

```
./mvnw.cmd test -Dtest=OrderServiceTest  → 14 passed (1 new)
./mvnw.cmd test (full suite)             → 33 passed, 0 failed (was 32)
```

## Left for you (flagged, not guessed)

- The study guide's other half of this finding — "define a maximum stock
  policy" for `release()`'s additive update — is separate (an upper-bound
  policy decision, not a correctness bug) and planned for a later
  iteration alongside line-count/quantity abuse limits.
