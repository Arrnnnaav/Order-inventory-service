# Iteration 6 — Deterministic pagination tie-breaker

Project: order-inventory-service
Date: 2026-11-26

## Research

Study guide finding: "Offset pagination degrades at deep pages and sort
ties are unstable — large offsets make DB skip many rows; equal
`created_at` values do not define a deterministic order," with the
recommended fix given verbatim: "Add unique tie-breaker (`created_at
DESC, id DESC`) and matching index." Confirmed in
`OrderRepository.findByStatusAndCreatedAtBetweenOrderByCreatedAtDesc`:
sorts only by `created_at DESC`. Two orders inserted in the same
millisecond (plausible under real concurrent load, and the benchmark's
own seed script bulk-inserts 500,000 rows with `now() - random() *
interval`, which can produce exact ties) have no defined relative order —
a page-2 request could return a row page 1 already returned, or skip one
entirely, depending on which arbitrary order Postgres happens to pick
that time.

## What changed

- `OrderRepository`: renamed the derived query method to
  `findByStatusAndCreatedAtBetweenOrderByCreatedAtDescIdDesc` — Spring
  Data's standard multi-property `OrderBy` chaining
  (`OrderByCreatedAtDescIdDesc` = order by `createdAt DESC`, then `id
  DESC`), the same pattern as the framework's own reference-doc example
  (`findByLastnameOrderByFirstnameAsc` chained further). Updated the one
  caller (`OrderService.search`).
- `src/main/resources/db/migration/V3__order_search_tiebreak_index.sql`:
  drops `idx_orders_status_created` and replaces it with
  `idx_orders_status_created_id (status, created_at DESC, id DESC)` so
  the new sort order stays index-served rather than falling back to a
  separate sort step.
- Updated every other place that named the old index by name:
  `OrderRepository`'s javadoc, `SearchIndexBenchmarkBench` (which creates
  its own throwaway copy of the index for its "with/without" comparison —
  updated to the 3-column version so it actually benchmarks what
  production now runs), and `README.md`'s benchmark table and "Pay and
  cancel"-adjacent findings reference in the study guide.
- `README.md`'s benchmark numbers (3.8 ms / 6.2 ms) are from the prior
  run against the 2-column index and were **not** re-measured — added an
  explicit note saying so rather than silently keeping old numbers
  attributed to a renamed index, or fabricating new ones.

## Test results

```
./mvnw.cmd test (full suite)  → 33 passed, 0 failed, unchanged from
  iteration 5 (compiles clean, no regression in any mocked unit test)
```

**Honest limitation — not fully live-verified.** The derived-query method
rename and the new Flyway migration are both only exercised by a real
Spring Data JPA bootstrap against a real Postgres instance (the excluded
`OrderServiceIT` / an actual app run) — none of the unit tests that make
up `mvn test` (`OrderStatusTest`, `OrderServiceTest`, `OrderControllerTest`)
boot a Spring context or touch a database, so a malformed derived-query
method name would compile fine here and only fail at runtime. Attempted
to start Docker Desktop and reach its daemon to run the real IT suite or
boot the app directly; `docker ps`/`docker version` both hung past a 20s
timeout repeatedly despite Docker Desktop's processes genuinely running
(`tasklist` showed `Docker Desktop.exe`, `com.docker.backend.exe` present) —
the daemon itself never became responsive in this session. Did not fake
a live-verified result. The `OrderByCreatedAtDescIdDesc` syntax is Spring
Data's standard, extensively documented multi-property chaining form
(matches the framework's own reference-doc example), which is why this
was still worth shipping rather than reverting — but it is reasoned
confidence from documented framework behavior, not a verified boot in
this environment. **Run `./mvnw.cmd test -Dtest=OrderServiceIT` (needs
`docker-compose up -d` healthy) before trusting this in production.**

## Left for you (flagged, not guessed)

- Live-verify this iteration's migration + repository rename once Docker
  is responsive — run the IT suite, or at minimum boot the app once and
  hit `GET /orders`.
- The study guide's companion recommendation — keyset pagination with a
  `(created_at, id)` cursor for large datasets, since offset pagination
  still degrades at deep pages regardless of tie-breaking — remains open;
  a bigger API-shape change than this iteration's scope.
