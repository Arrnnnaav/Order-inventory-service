# Iteration 8 — Classify duplicate-SKU conflicts distinctly, add the missing ProductController test

Project: order-inventory-service
Date: 2026-11-26

## Research

Study guide finding: "Broad `DataIntegrityViolationException` mapping —
unrelated integrity failures may appear as generic 409... Translate known
constraint violations deliberately... Test duplicate SKU separately from
idempotency collision." Confirmed `ApiExceptionHandler.integrity()`
caught every `DataIntegrityViolationException` and returned the same
generic `"conflict"` regardless of cause. `OrderService.place()` already
handles its own idempotency-key race explicitly (catches it, looks up the
winner, replays) before it would ever reach this handler — so in
practice the generic handler's only real caller today is
`ProductController.create()` on a duplicate SKU, which it was giving no
useful detail for.

Also confirmed the study guide's implicit second finding directly: **no
`ProductController` test existed at all** — not duplicate-SKU, not the
happy path, nothing. "Test duplicate SKU separately from idempotency
collision" can't be done without a test file to put it in.

## What changed

- `ApiExceptionHandler.integrity()`: inspects the root cause's message for
  `"(sku)"` — the column name Postgres's own `DETAIL: Key (sku)=(...)
  already exists` always includes for a single-column unique violation —
  and returns a distinct `duplicate_sku` 409 instead of the generic
  `conflict`. Matching on Postgres's own stable, documented DETAIL format
  rather than guessing its auto-generated constraint name (which would be
  more fragile and unverifiable without a live DB — see the honest gap
  below).
- New `src/test/java/com/arnav/orders/web/ProductControllerTest.java`
  (didn't exist before): create-is-201, duplicate-SKU-is-409-with-
  duplicate_sku, an unrelated integrity violation still falls back to the
  generic `conflict` (proves the classification doesn't over-match),
  invalid body is 400, unknown product is 404.

## Test results

Verified the classification actually works: stashed the
`ApiExceptionHandler` fix, reran `ProductControllerTest` — the new
duplicate-SKU test failed as expected (got generic `conflict` instead of
`duplicate_sku`); restored, reran — passes, and the unrelated-violation
test confirms the match is specific (`products_price_cents_check`'s
message doesn't contain `(sku)`, so it still gets `conflict`).

```
./mvnw.cmd test -Dtest=ProductControllerTest  → 5 passed (all new -- the file didn't exist)
./mvnw.cmd test (full suite)                  → 39 passed, 0 failed (was 34)
```

## Left for you (flagged, not guessed)

**Honest limitation**, same as iteration 6: the `"(sku)"` match is tested
against a hand-crafted exception message shaped like Postgres's
documented DETAIL format, not against a real Postgres unique-violation
produced by an actual duplicate insert — Docker's daemon was still
unresponsive in this session (see iteration 6's note; still checking in
the background). Postgres's DETAIL format for a single-column unique
violation is extremely stable and widely relied on in real Spring+Postgres
code, which is why this ships, but it's reasoned confidence from
documented driver/DB behavior, not a live-verified match. Confirm against
a real duplicate-SKU `POST /products` once Docker is responsive.
