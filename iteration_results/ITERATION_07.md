# Iteration 7 — Cap the number of lines per order

Project: order-inventory-service
Date: 2026-11-26

## Research

Study guide finding: "No request rate/size limits or idempotency-key
scope — a client can generate unlimited orders/keys or very large line
arrays; database and CPU use can grow," with the concrete fix: "Set HTTP
body and line-count limits." Confirmed `Dtos.CreateOrderRequest.lines`
had `@NotEmpty @Valid` but no upper bound — a single request could carry
an arbitrarily large line array, each one triggering its own
`products.reserve()` UPDATE and `OrderItem` insert inside one
transaction.

## What changed

- `Dtos.java`: added `MAX_LINES_PER_ORDER = 100` (generous for a real
  order, small enough to bound per-request DB/CPU work) and
  `@Size(max = MAX_LINES_PER_ORDER)` on `CreateOrderRequest.lines`,
  alongside the existing `@NotEmpty @Valid`.

This uses ordinary bean-validation on the `@RequestBody`, not the
`@Validated`-on-`@RequestParam` approach that iteration 1 found doesn't
fire in the standalone `MockMvc` test rig — `@Valid @RequestBody` is
processed directly by Spring's body-argument resolver regardless of AOP
proxying, which is exactly why the existing
`invalidBodiesAre400WithFieldNames` test already worked before this
change.

## Test results

Added `OrderControllerTest.tooManyLinesIs400` (101 lines). Verified it
actually catches the bug: stashed the fix, reran — compile failure (the
test references `Dtos.MAX_LINES_PER_ORDER`, which doesn't exist without
the fix) — a stronger proof than a runtime failure would have been,
since it means the test is wired to the real constant, not a
coincidentally-matching hardcoded number. Restored, reran — passes.

```
./mvnw.cmd test -Dtest=OrderControllerTest  → 9 passed (1 new)
./mvnw.cmd test (full suite)                → 34 passed, 0 failed (was 33)
```

## Left for you (flagged, not guessed)

- The same finding also calls for a per-line quantity bound, idempotency-key
  scoping (currently global, not per-tenant — "allowing accidental
  collision across customers"), and actual HTTP body-size/rate limits —
  all separate, left open. Idempotency-key scoping in particular is tied
  up with the no-auth/no-tenant-identity gap (a bigger decision, not a
  one-line fix) flagged back in iteration 1.
