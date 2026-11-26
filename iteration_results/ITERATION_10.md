# Iteration 10 — DB-level backstop: one order_item per product per order

Project: order-inventory-service
Date: 2026-11-26

## Research

Study guide finding, left open since iteration 2: "Schema constraints do
not ensure one item per product per order or positive total lines —
current service validation provides some checks, but database writers
can bypass them," with the suggested fix: "add appropriate unique/check
constraints (`UNIQUE(order_id, product_id)` if normalized)."

`OrderService.place()` already rejects duplicate `productId`s in a
request (iteration 2), but that's application-level — it only protects
the one code path that calls it. The database itself had no constraint
stopping a future writer (a batch job, a fixed bug that reintroduces the
old behavior, a direct `INSERT`) from putting two `order_items` rows for
the same `(order_id, product_id)` pair.

While researching this, also checked the finding's second half —
"positive total lines" — against the actual schema: `V1__schema.sql`
already has `CHECK (quantity > 0)` on `order_items.quantity`. No gap
there; didn't add anything redundant.

## What changed

- `src/main/resources/db/migration/V4__order_items_one_per_product.sql`:
  `ALTER TABLE order_items ADD CONSTRAINT uq_order_items_order_product
  UNIQUE (order_id, product_id)` — a backstop, not a replacement, for the
  application-level check.
- Did **not** add bespoke error classification for this constraint in
  `ApiExceptionHandler` (the pattern iteration 8 built for duplicate
  SKUs) — today's only code path (`OrderService.place()`) already
  rejects the duplicate before any `INSERT` is attempted, so this
  constraint can't currently be hit in practice. Adding specific
  handling for an error no current code path can trigger would be
  speculative; it falls through to the existing generic `conflict` 409,
  which is an honest, correct response if it's ever hit by future code.
- Marked the study guide's finding row as addressed with today's date.

## Test results

```
./mvnw.cmd test (full suite)  → 41 passed, 0 failed, unchanged from
  iteration 9 (a migration-only change — nothing in the mocked unit
  suite exercises Flyway or a real schema)
```

**Honest limitation, same as iterations 6 and 8.** This migration was
**not** live-verified against a real Postgres instance. Tried Docker one
more time before writing this — `docker ps` still timed out after 10s.
Docker's daemon never became responsive at any point in this session
despite its processes genuinely running. The SQL itself is a single,
unremarkable `ALTER TABLE ... ADD CONSTRAINT ... UNIQUE (...)` — about as
low-risk as a migration gets syntactically — but "low risk" is not the
same as "verified," and this session cannot honestly claim the latter.
**Run `./mvnw.cmd flyway:migrate` (or boot the app) against a real
Postgres before trusting V3 or V4 in anything that matters.**

## Session summary — iterations 1 through 10

Ten real, researched, tested improvements, each verified by stash-and-
rerun where the fix was unit-testable (1, 2, 3, 4, 5, 7, 8, 9):
boundary validation (negative page/size/blank key → 400 instead of 500),
duplicate-productId rejection, overflow-safe totals, PAID made terminal
(a real inventory/payment-divergence correctness gap), loud failure
instead of silent stock loss on a corrupted release, a deterministic
pagination tie-breaker, a line-count abuse limit, distinct duplicate-SKU
classification plus the `ProductController` test suite that didn't
exist, and no longer echoing the idempotency key. Two (6, 10) are
migration-only changes that could not be live-verified in this session
because Docker's daemon never became responsive, despite real attempts
across the whole session (not a quick give-up) — flagged honestly in
both their own writeups and here, rather than claimed as verified.

Test count: 24 → 41 (mocked unit suite; the DB-only `OrderServiceIT` and
the destructive `SearchIndexBenchmarkBench` are both excluded from `mvn
test` by design and were not run for the same Docker reason).
