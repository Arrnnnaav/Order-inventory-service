# Iteration 3 — Overflow-safe monetary totals

Project: order-inventory-service
Date: 2026-11-26

## Research

Study guide finding: "`unitPriceCents * quantity` and addition are
unchecked. A sufficiently large valid DB price and quantity can wrap and
produce a wrong total; DB check only catches some negative results, not
positive wraparound." Confirmed by reading `Order.addItem()`: plain
`long * int` and `+=`, no overflow check — `Long.MAX_VALUE * 2` silently
wraps to a negative number rather than throwing, and `priceCents`/`stock`
are only validated `>= 0` at product-creation time (`Dtos.CreateProductRequest`),
not bounded above.

While fixing this, noticed a second, smaller issue in the same method:
the original code called `items.add(...)` *before* computing the new
`totalCents` — so if the total computation ever failed partway, an item
would already be in the list with no corresponding total. Reordered to
compute both overflow-checked values first, then mutate `items`/`totalCents`
together, so a thrown exception leaves the `Order` completely untouched
rather than partially mutated.

## What changed

- `Order.addItem()`: `Math.multiplyExact`/`Math.addExact` instead of
  plain `*`/`+=`; throws `ArithmeticException` on overflow instead of
  wrapping. Mutation order fixed so a throw leaves the order unmodified.
- `OrderService.createOrder()`: catches that `ArithmeticException` at the
  call site and rethrows as `Errors.BadRequest` (already mapped to 400)
  with the offending `productId` in the message, instead of letting a raw
  `ArithmeticException` reach the API layer as an unhandled 500. Since
  this throw happens inside the `tx.execute()` transaction, the stock
  `reserve()` for that line (and any earlier lines in the same order) is
  rolled back along with it — same pattern already used for
  `InsufficientStock`/`NotFound`.

## Test results

Added `OrderServiceTest.overflowingTotalIsRejectedNotSilentlyWrapped`
(product priced at `Long.MAX_VALUE`, quantity 2). Verified it actually
catches the bug: stashed the fix, reran — failed as expected (the order
silently succeeded with a wrapped/negative total instead of being
rejected); restored, reran — passes.

```
./mvnw.cmd test -Dtest=OrderServiceTest  → 12 passed (1 new)
./mvnw.cmd test (full suite)             → 30 passed, 0 failed (was 29)
```

## Left for you (flagged, not guessed)

- The study guide also suggests "Consider PostgreSQL `NUMERIC` and
  `BigDecimal` if range requires it" — not done here. `Math.multiplyExact`/
  `addExact` closes the silent-wraparound bug without a schema/type
  change; moving to `BigDecimal` is a bigger, separate decision (changes
  the wire format and every call site) left for you if the business
  actually needs amounts beyond `long` cents range.
- The DB-level `UNIQUE(order_id, product_id)` constraint flagged in
  iteration 2 is still open.
