# Order & Inventory Service: End-to-End Study and Interview Guide

This guide is based on the code in this repository. It is designed to take you from your completed Spring Boot basics, REST, JPA, and CRUD work to explaining, extending, and defending this project in a senior software engineering interview.

## 1. What you are building

This is a single Spring Boot application backed by PostgreSQL. It creates products, accepts orders, reserves limited stock, changes order state, and searches orders. Its central correctness requirement is: **concurrent requests must not sell more units than are available, and a retry must not create a second order or reserve stock twice.**

The request path is:

```text
HTTP client
  -> OrderController / ProductController (HTTP, DTO validation, status codes)
  -> OrderService (business rules, transaction boundaries, idempotency)
  -> Spring Data repositories (JPA plus conditional update queries)
  -> PostgreSQL (constraints, row locks, transactions, indexes)
```

Flyway owns schema changes. Hibernate validates the mapped schema at startup; it does not create or mutate it. The service currently has no authentication, payment integration, refund flow, queue, warehouse dimension, deployment configuration, or operational monitoring. The README deliberately identifies several of these omissions.

### Main data model

| Table/entity | Purpose | Important rules |
|---|---|---|
| `products` / `Product` | SKU, name, cents price, available stock | SKU unique; price and stock nonnegative |
| `orders` / `Order` | Customer, idempotency key and request hash, status, total, creation time | Idempotency key unique; status constrained; total nonnegative |
| `order_items` / `OrderItem` | Product ID, quantity, price snapshot for one order line | Order FK; quantity positive; unit price nonnegative |

An order item stores the unit price at order time. This is a useful historical snapshot: changing a product price later must not rewrite the amount an existing customer agreed to pay. Product ID is stored as a scalar rather than a JPA relationship, while order items are a lazy one-to-many association fetched explicitly for response paths.

## 2. Read the code in this order

1. `README.md`: stated behavior, design decisions, tests, benchmark, scope.
2. `src/main/resources/db/migration/V1__schema.sql` and `V2__order_search_index.sql`: durable data model and index.
3. `web/Dtos.java`, then `OrderController.java` and `ApiExceptionHandler.java`: HTTP contract and validation.
4. `service/OrderService.java`: transaction boundaries, inventory, idempotency, transitions, hashing.
5. `repository/ProductRepository.java` and `OrderRepository.java`: atomic SQL and fetch/query behavior.
6. `domain/OrderStatus.java`, `Order.java`, `OrderItem.java`, `Product.java`: domain model.
7. `src/test/java/...`: what is tested with mocks, what is tested against PostgreSQL, and what is benchmarked.
8. `application.properties`, `docker-compose.yml`, and `pom.xml`: runtime defaults, local database, libraries and test lifecycle.

For every behavior, trace one example from HTTP request through SQL and back. Be able to answer where it becomes atomic, what can fail, what rolls back, and what response the caller receives.

## 3. Existing behavior, step by step

### Place an order

`POST /orders` requires an `Idempotency-Key` header and a validated body. The service hashes a canonical representation of customer ID and product/quantity lines, checks whether that key already exists, then starts a transaction. It loads products, sorts lines by product ID, and reserves each line using `UPDATE products SET stock = stock - :qty WHERE id = :id AND stock >= :qty`. A zero-row update means not enough stock. The order and item price snapshots are saved and flushed in the same transaction. A failure on a later line rolls back earlier reservations.

The unique key on `orders` is the final arbiter if two first attempts race. The losing transaction is rolled back, then the service reads and returns the winner if the request hash matches. New order returns 201; same-key replay returns 200; same key with a different body returns 422.

### Pay and cancel

`PLACED -> PAID` and `PLACED -> CANCELLED` are allowed by the current enum; `PAID` and `CANCELLED` are both terminal. The service reads status and items, then issues a compare-and-set update (`WHERE id = ? AND status = ?`). Only one concurrent state change can affect a row from the state it read. Cancellation restores every item's quantity inside the same transaction as the status change. A repeated cancellation cannot restore stock again because the transition no longer matches. **2026-11-26: `PAID -> CANCELLED` was removed** (it used to restock a paid order without modeling a refund, a real inventory/payment divergence risk once real payment is added) -- see the finding below, now addressed.

### Search orders

`GET /orders?status=&from=&to=&page=&size=` returns a newest-first `Slice`, which avoids a separate total-count query. The composite `(status, created_at DESC)` index supports status equality, time range, and ordering. The benchmark records about 6.3x lower p50 latency for its 500,000-row seeded dataset. These numbers describe one local setup and workload, not a general production guarantee.

## 4. Correctness and system design concepts to master

### Atomicity and database transactions

Atomicity means all order lines and stock updates commit together or none do. The transaction starts through `TransactionTemplate`; repository updates and the order insert participate in it. `saveAndFlush` forces insert/constraint errors to surface inside the `try` handling the idempotency race. Explain the difference between an application-level sequence and one database transaction. Explain why a mocked repository test cannot prove PostgreSQL locking or rollback behavior.

### Concurrency control and isolation

The stock decrement is a conditional write. PostgreSQL serializes conflicting writes to the product row; after waiting, the condition is evaluated against the current row, so only enough requests succeed. The database `CHECK(stock >= 0)` is a second invariant guard. The application does not first read stock and later write a stale value.

The state transition is another conditional write. It behaves like compare-and-set: update only if the state is still the state observed. This closes a read-then-write race for pay versus cancel. For cancellation, the status write and stock releases share a transaction, so one cannot commit without the other.

Know what transaction isolation level is in effect by default for PostgreSQL, what a row lock is, how a lost update differs from overselling, and why stronger isolation is not automatically a better choice. Know that deadlocks can still occur from other lock paths; sorting IDs gives a consistent lock order for the product rows this flow touches, while robust systems may also retry transient deadlock/serialization failures.

### Idempotency and at-least-once delivery

Clients retry when a response is lost or a timeout is ambiguous. An idempotency key makes repeating a request safe for the retention period. The unique constraint, request fingerprint, and transaction together handle simultaneous first attempts. The hash must use a canonical, unambiguous encoding; delimiters can be ambiguous if fields themselves can contain them. Decide whether line ordering is semantically irrelevant, and whether duplicate lines should be rejected or combined before hashing and reservation.

Idempotency does not mean “the server only receives a request once”; it means multiple attempts have one durable effect. Define key scope (global, customer, or tenant), maximum length, expiration/retention, behavior for in-progress work, and whether failures are cached. A key must be bound to an authenticated principal once authentication exists.

### Consistency and invariants

State invariants belong as close to the data as practical: API validation catches bad input early, domain code expresses allowed transitions, conditional SQL protects concurrent changes, and DB constraints protect persisted data from every writer. Know which rule each layer guarantees and what breaks if someone bypasses a layer.

Useful invariants to articulate:

- Stock never falls below zero.
- Every accepted order has all its lines and the matching stock reservation.
- An idempotency key maps to one canonical request and one order.
- An order transition occurs only from an allowed source state.
- Stock is released at most once for an order cancellation.
- Totals equal the sum of line quantity times unit-price snapshot, within numeric range.

## 5. Findings: risks, impact, and practical fixes

These are code-review findings and design gaps, not claims that every issue is exploitable in a deployed system. The service has no auth/deployment layer, and some omissions are called out as intentional in the README.

### High priority before exposing this beyond a trusted local environment

| Finding | Why it matters | Concrete fix / study task |
|---|---|---|
| No authentication or authorization | Anyone able to reach these endpoints can create products, place/pay/cancel orders, and read orders by guessing IDs. `customerId` is caller-controlled, so it is not proof of identity or ownership. | Add Spring Security with an authenticated identity; derive customer/tenant from the principal; authorize reads and mutations against ownership/roles; test unauthorized and cross-customer access. Put product administration behind a separate role. |
| Default database credentials and exposed Compose port | `orders/orders` is suitable only for local development. The port is bound on all interfaces by default on many setups. | Keep local defaults in a dev-only compose profile; use secrets in deployed environments, least-privilege DB roles, network restrictions, TLS where appropriate, and bind local port to loopback. Never ship sample credentials as production configuration. |
| Missing upper bounds and cross-field validation | `size` is only capped above at 100; negative size or page can throw an argument exception and become a 500. `from > to` is accepted. Idempotency header length/blankness is unchecked and DB errors can be misleading. | Validate `page >= 0`, `1 <= size <= 100`, `from <= to`; bound time span if needed; validate key nonblank and <= 100 chars; return stable 400 errors. Add controller/API tests for boundaries. |

### Correctness and data integrity

| Finding | Why it matters | Concrete fix / study task |
|---|---|---|
| Duplicate product IDs are accepted in lines | Hashing and reservation treat duplicates as separate lines. The total is mathematically additive, but clients may expect one line per product, and the fingerprint differs between `[A x 2, A x 3]` and `[A x 5]`. | Pick a contract: reject duplicates with validation, or normalize by product ID and sum quantities before hash and reserve. Check integer overflow while combining. Add regression tests. |
| Monetary arithmetic can overflow `long` | `unitPriceCents * quantity` and addition are unchecked. A sufficiently large valid DB price and quantity can wrap and produce a wrong total; DB check only catches some negative results, not positive wraparound. | Bound prices/quantities and use `Math.multiplyExact`/`Math.addExact`, mapping overflow to 400/422. Consider PostgreSQL `NUMERIC` and `BigDecimal` if range requires it. Add boundary tests. |
| Product values are read before reservation | Price snapshot is taken from the catalog loaded before the stock update. If product price updates are later introduced, price semantics need a defined point-in-time rule. | Define price lock/snapshot semantics. In a write/update flow, use a consistent transaction strategy (lock/version, or conditional price/version check) and test a concurrent price change. Current API has no product update endpoint. |
| Canceling a paid order restocks without refund | Inventory and payment state would diverge if real payment were added. | **Addressed 2026-11-26:** `PAID -> CANCELLED` removed from `OrderStatus`; cancelling a paid order now returns `invalid_transition` (409). Still open: model refund states and payment provider outcomes explicitly when real payment is added; use a durable workflow/saga and reconciliation rather than a local DB transaction atomic with an external provider. |
| `release` has no explicit upper bound or affected-row handling | A missing product row or corrupted data can make restoration a no-op. Unbounded additive updates also need a maximum stock policy. | Check row count, define maximum stock and enforce it in SQL; consider inventory ledger entries for auditable adjustments. |
| Schema constraints do not ensure one item per product per order or positive total lines | Current service validation provides some checks, but database writers can bypass them. | **One-item-per-product addressed 2026-11-26:** `UNIQUE(order_id, product_id)` added (V4 migration), backstopping `OrderService.place()`'s own duplicate-productId rejection (iteration 2) against any future writer that bypasses it. Positive-total-lines is already a DB `CHECK (quantity > 0)` on `order_items` (V1) — no gap found there. |

### Availability, abuse, and operational readiness

| Finding | Why it matters | Concrete fix / study task |
|---|---|---|
| No request rate/size limits or idempotency-key scope | A client can generate unlimited orders/keys or very large line arrays; database and CPU use can grow. Keys are global, allowing accidental collision across customers. | Set HTTP body and line-count limits, rate limits, key scope (for example unique `(tenant_id, key)`), retention policy, and quotas. Rate-limit by authenticated principal/IP. |
| Broad `DataIntegrityViolationException` mapping | Unrelated integrity failures may appear as generic 409. The idempotency catch also assumes a lookup by key will find the winner; this is sensible for the intended race but deserves careful exception classification. | Translate known constraint violations deliberately; keep unexpected failures as server errors with correlation IDs. Test duplicate SKU separately from idempotency collision. |
| Errors expose supplied idempotency key | The key is echoed in the 422 message. It is caller-provided rather than a server secret, but it may contain sensitive or log-hostile text. | Avoid echoing full key; constrain allowed characters/length; avoid logging raw keys and customer data. Return stable error codes and a safe detail. |
| No observability or health/readiness design | There is no documented metrics, tracing, structured logs, or production health policy. Concurrency incidents and pool exhaustion would be difficult to diagnose. | Add Spring Boot Actuator/health, metrics for request rates/errors/latency, DB pool saturation, stock conflicts, and transition conflicts; use correlation IDs and redact PII. Define readiness separately from liveness. |
| Pool size is a fixed default of 20 | Useful locally, but it must be sized against DB connection budget, app replica count, query latency, and concurrency. Excessive pools can overload PostgreSQL. | Load test realistic traffic, observe Hikari wait/active metrics, budget `replicas × pool size` under DB max connections, add timeouts and backpressure. |
| Offset pagination degrades at deep pages and sort ties are unstable | Large offsets make DB skip many rows; equal `created_at` values do not define a deterministic order. | **Tie-breaker addressed 2026-11-26:** `ORDER BY created_at DESC, id DESC` + matching `idx_orders_status_created_id` index. Still open: deep-offset degradation itself — keyset pagination with a `(created_at, id)` cursor, for large datasets. |
| Benchmark is workload-specific and destructive to its local DB data | The benchmark truncates tables, drops/recreates an index, and inserts 500k rows. It must only run on a disposable database. p50/p95 from 40 runs are noisy and currently median/index arithmetic is approximate. | Use isolated benchmark DB/schema; never point at shared/prod DB. Repeat runs, report environment, warm/cold cache, confidence and plans, use a proper benchmark harness for publication. |

### Suggested order to remediate

1. Boundary validation, request limits, duplicate-line policy, overflow-safe totals.
2. Authentication/ownership and admin authorization before network exposure.
3. Correct paid-order cancellation semantics before integrating payment.
4. Database constraints and migration review; then error mapping and stable error contract.
5. Observability, timeouts, connection budget, rate limiting, deployment secrets/networking.
6. Deterministic/keyset pagination and workload-specific load testing if scale calls for it.

## 6. A 10-week intensive study plan

Suggested pace: 2–3 focused hours per day, 5 days each week. Each week produces a small artifact. Explain every diagram and code path aloud as if in a design review. If you have fewer hours, keep the order and stretch the calendar.

| Week | Focus and topics | Work in this repo | Deliverable / checkpoint |
|---|---|---|---|
| 1 | Java 21, classes/records/enums, collections, generics, streams, exceptions, immutability, SOLID and composition | Trace DTO → service → repository → entity. Explain dependency injection, constructor injection, JPA entities vs records/DTOs. | One-page component map; explain `OrderService.place` without notes. |
| 2 | HTTP, REST semantics, JSON, status codes, validation, error contracts, API evolution | Walk every endpoint and validation path. Add a written OpenAPI-style contract (or produce it manually). Study idempotent POST and retry behavior. | Example requests/responses and endpoint contract including failure cases. |
| 3 | SQL and relational modeling: keys, constraints, FK, normalization, transactions, indexes, query plans | Draw ERD. Run through both migrations. Explain why price snapshot exists, why `order_items` has FK, and how the search index matches the query. | ER diagram, 5 SQL queries, and a spoken EXPLAIN/index explanation. |
| 4 | Spring internals: IoC, beans, MVC, validation, exception advice, AOP/proxies, transaction management, configuration | Follow app startup, repository creation, `TransactionTemplate`, and integration test wiring. Compare TransactionTemplate with `@Transactional` proxy behavior. | 10-minute Spring request lifecycle walkthrough; list transaction boundary and failure propagation. |
| 5 | JPA/Hibernate: persistence context, entity lifecycle, dirty checking, lazy loading, fetch joins, N+1, flush | Explain open-in-view=false and the replay lazy-loading regression in README. Inspect fetch-join queries and bulk update clearing. | Reproduce the conceptual bug on paper; write a fetch strategy checklist. |
| 6 | DBMS concurrency: ACID, MVCC, locks, isolation, atomic conditional update, lost update, deadlock, retry | Trace two buyers for one remaining unit; trace two orders with reversed product order; trace pay vs cancel. | Three concurrency timelines and explanation of which SQL statement is the linearization point. |
| 7 | Distributed systems: timeout ambiguity, at-least-once delivery, idempotency, consistency, clocks, sagas, outbox | Explain duplicate key race and why a DB transaction cannot include a payment provider. Design a payment/refund extension on paper. | Sequence diagram for order retry; saga and outbox design note. |
| 8 | Security: threat modeling, authentication/authorization, OWASP API risks, secrets, injection, abuse/rate limit, PII | Threat-model public endpoints. Propose identity/tenant ownership and admin role boundaries. Review all user-controlled inputs. | Threat model with assets, entry points, threats, mitigations, and residual risks. |
| 9 | OS, networking, reliability, deployment, observability, capacity | Study threads/executors, blocking JDBC, connection pools, TCP/HTTP timeouts, DNS/TLS, container networking, health checks. Estimate DB connection budget. | Capacity worksheet for 2, 10, and 50 app replicas; define 3 SLOs and alert signals. |
| 10 | Interview consolidation and system design practice | Present current design in 5 minutes; answer question bank below; defend tradeoffs and improvements. Implement or precisely specify one priority fix. | 45-minute mock interview recording/notes; final architecture and risk review. |

### Weekly rhythm

- Day 1: learn concepts from a primary course/book and make a glossary.
- Day 2: map concepts to exact classes, SQL, and endpoints in this project.
- Day 3: draw a sequence or state diagram from memory; check it against code.
- Day 4: solve questions aloud and write one small design/change proposal.
- Day 5: review weak areas, explain the topic without notes, update the artifact.
- Weekend: optional 60–90 minute cumulative review; do not skip sleep to increase hours.

## 7. Core CS topics mapped to this service

### DBMS

Study relational model, primary/foreign/unique keys, check constraints, normalization, indexes and B-tree access, query planning, ACID, MVCC, locks, isolation anomalies, WAL/durability, deadlocks, migrations, connection pools, backup/restore, and schema evolution. Apply them to stock reservation, unique idempotency keys, rollback, and the status/time index. Be able to explain why “check stock then update” is unsafe and how one conditional update fixes it.

### OOP and Java

Study encapsulation, abstraction, polymorphism, composition, SOLID, immutability, interfaces, generics, records, enums, checked/unchecked exceptions, collection complexity, equality/hash contracts, streams, concurrency basics, and overflow. Relate controller/service/repository responsibilities to separation of concerns. Discuss the benefits and tradeoffs of entities with mutable ORM state versus immutable API records. Review whether domain rules live in the domain or service and how to prevent invariant bypass.

### Operating systems and concurrency

Study processes vs threads, scheduling, synchronization, race conditions, deadlocks (four Coffman conditions), memory/heap/stack, file descriptors, blocking I/O, thread pools, context switching, and backpressure. Here each request may occupy a server thread and a DB connection while doing blocking JDBC work. More request threads than available connections can increase waiting rather than throughput.

### Computer networks

Study DNS, TCP handshake/retransmission, TLS, HTTP/1.1 keep-alive, HTTP/2, proxies/load balancers, timeouts, retries, connection pooling, NAT/container port mapping, and status codes. A timeout does not reveal whether the server committed the order; hence the same idempotency key must be reused on retry. Know why retries need budgets/backoff/jitter and why retrying non-idempotent side effects is dangerous.

### Algorithms and data structures

Understand sorting lines by product ID is `O(n log n)` and bounds lock acquisition order; map lookup for loaded products is expected `O(1)`; a B-tree index reduces scanned rows but adds write/storage costs; offset pagination becomes more expensive as offsets grow. Evaluate line-count caps to prevent unbounded CPU/locks/SQL work.

### Distributed systems and system design

Study consistency, availability, partition tolerance in context (not as a slogan), replication lag, leader/follower behavior, retries, idempotency, deduplication, outbox, sagas, queues, cache invalidation, sharding, hot keys, rate limiting, circuit breakers, and eventual consistency. The current app is one service and one relational database; do not add microservices or a queue without a requirement. For external payments, use durable state/workflow and reconciliation rather than pretending one DB transaction spans both systems.

## 8. System design exercises for this project

For each exercise, start with requirements and invariants, estimate scale, draw components/data, show the write path, handle failure and concurrency, then discuss tradeoffs and observability.

1. **Design the current order system from scratch.** Focus on no overselling, all-or-nothing multi-line order, idempotent retries, and browse/search.
2. **Scale to 10,000 order requests/second.** Ask about workload skew and SKU hot spots. Explore partitioning, queue-based reservation, per-SKU serialization, sharding, and whether overselling is allowed. Quantify connection pool and DB limits before naming technology.
3. **Add real payment.** Inventory reservation expiry, provider idempotency, payment success/failure, duplicate/out-of-order webhooks, cancel/refund, compensation, outbox, reconciliation, and customer-visible pending state.
4. **Add multiple warehouses.** Change inventory key to `(warehouse_id, product_id)`, choose allocation policy, reserve multiple warehouses atomically or via workflow, and handle partial shipment.
5. **Support flash sales for one hot SKU.** Discuss row contention, admission control, queue fairness, reservation tokens, inventory partitioning, consistency and oversell policy.
6. **Build order search for millions/billions of rows.** Compare composite B-tree, keyset pagination, read replica, partitioning, search index service, and freshness requirements. Keep the relational DB as source of truth unless requirements justify a separate projection.
7. **Operate after a regional outage.** Discuss backup/PITR, replication, RPO/RTO, failover, idempotency across regions, split brain, and how clients retry safely.

## 9. Interview question bank with answer outlines

Answer in your own words first. An outline signals what a strong answer should cover; it is not a script to memorize.

### Project and architecture

1. **Walk me through the architecture.** Name HTTP/controller, validation, service rules/transactions, repository SQL, PostgreSQL constraints/indexes, Flyway and tests. Trace one create-order request end to end.
2. **What is the hardest correctness problem here?** Concurrent inventory. State the invariant, unsafe read-then-write, conditional update, DB check, transaction rollback, and concurrency integration test.
3. **Why use a relational database instead of a document store?** Orders have relational constraints and atomic multi-row inventory/order updates. A document DB could work with different modeling/transaction costs; choose from invariants and access patterns.
4. **Why are controller, service, and repository separate?** HTTP concerns, business orchestration/transactions, and persistence/query concerns change for different reasons; improves testability and contract clarity.
5. **What would you change first before production?** Identify no auth/ownership as the first exposure blocker, then validation/limits/overflow and paid cancellation semantics; mention monitoring/secrets/operations.

### Transactions and concurrency

6. **Why can’t we read stock, check it, then save stock minus quantity?** Two requests can read the same old value and both write decremented state. Conditional SQL makes test and mutation one database operation.
7. **Where is the stock reservation’s linearization point?** The successful conditional `UPDATE` on the product row; transaction commit makes the whole order/reservation durable and visible.
8. **What if line three is out of stock after lines one and two were reserved?** The runtime exception exits the transaction; rollback restores earlier row updates and no order is committed. Verify with real PostgreSQL test.
9. **How does sorting prevent a deadlock?** Competing transactions lock overlapping product rows in the same global ID order, removing the reversed-order cycle for this path. It does not eliminate every possible deadlock; other paths can use different locks.
10. **How does pay race with cancel?** Both read a state; conditional update from that state allows one update. The loser sees zero rows and reports conflict. Cancellation releases stock in the same transaction as its successful transition.
11. **Could serializable isolation replace the SQL condition?** It may detect/abort conflicts, but requires retry handling and can cost more. The conditional update expresses this invariant directly and works with row-level locking; choose based on all invariants.
12. **What is the difference between atomicity and isolation here?** Atomicity rolls back all order lines together; isolation/concurrency control prevents conflicting transactions from violating stock/state invariants.

### Idempotency and distributed behavior

13. **Why use an idempotency key if the database is transactional?** A DB commit may succeed while the response is lost; the client retries. The key lets repeated attempts return the same durable result.
14. **How does the simultaneous first-request race work?** Both can see absence; unique constraint allows one insert; loser transaction rolls back stock too, then looks up winner and verifies hash.
15. **What if the same key has a different body?** Compare canonical request hash and reject. Hash encoding needs unambiguous canonicalization and duplicate-line policy; scope it to tenant/customer when auth exists.
16. **How long should idempotency keys live?** Based on client retry horizon, business duplicate risk, storage, and compliance. Expiring keys too early can allow a late retry to place a duplicate order; define retention and cleanup behavior explicitly.
17. **What does “exactly once” mean here?** The system creates one durable order effect per key, despite at-least-once request delivery. The network itself cannot promise request delivery exactly once.
18. **Why is a payment provider not inside this DB transaction?** It is an independent system; a DB rollback cannot undo a charge. Use provider idempotency, durable state transitions, outbox/workflow, webhook deduplication, compensation/refund and reconciliation.

### JPA, SQL, and API

19. **Why `open-in-view=false`?** Avoid DB sessions/queries during response rendering and expose lazy-loading mistakes near service boundaries. Fetch required associations explicitly; README documents a replay bug this surfaced.
20. **Why fetch items by query on replay?** Response needs item data after service returns. Fetch join loads it within repository query, avoiding a lazy initialization exception.
21. **What is an N+1 query?** One query loads parents, then one query per parent loads a relation. Search returns summaries without item collection to avoid that pattern; detail fetches one order and items.
22. **Why `Slice` instead of `Page`?** It needs to know whether another page exists but avoids exact total count query. If UX requires total count, accept/query it deliberately or use a different contract.
23. **How did you choose the index?** Filter equality on status, range/order on created_at, and index order supports newest first. Validate with `EXPLAIN (ANALYZE, BUFFERS)` on representative data; indexes cost writes and disk.
24. **What should change in pagination?** Validate parameters; add ID tie-break for stable ordering; keyset/cursor pagination for deep pages.
25. **What happens on duplicate SKU?** Unique DB constraint rejects it; current global integrity advice returns conflict. For a stronger API, identify the exact constraint and return a stable duplicate-SKU error.
26. **Why use cents as `long`?** Avoid binary floating-point currency errors for ordinary fixed two-decimal currencies. Define currency and scale; guard overflow and handle currencies with different minor-unit rules if expanding.

### Security, reliability, and scale

27. **Who can read `/orders/{id}`?** In current code, any reachable caller; this is an authorization vulnerability. Derive identity from authentication and check ownership/tenant on every access.
28. **Can a caller claim someone else’s `customerId`?** Yes. It is caller input with no identity binding. Do not trust it as authorization; derive or verify it against authenticated principal.
29. **What input abuse is possible?** Huge lines/body, invalid page parameters, unbounded key cardinality, request floods, and costly searches. Add size/rate/line limits and validation; monitor and enforce quotas.
30. **How do you choose pool size?** DB max connections divided across all app replicas and other clients with headroom; measure active/waiting connections and query times under load; apply timeouts/backpressure.
31. **What metrics would you add?** Request latency/rate/errors by route, DB connection active/idle/pending, pool wait, transaction/deadlock failures, stock conflict rate, idempotency replays/conflicts, order transition conflict, and search latency. Avoid high-cardinality labels like raw customer IDs.
32. **How to handle transient deadlocks/timeouts?** Classify retryable DB errors; retry the entire transaction with bounded exponential backoff and jitter, only when the operation is safe/idempotent. Keep total deadline and retry budget.
33. **When would you add a queue?** When asynchronous acceptance, smoothing bursts, decoupling, or throughput isolation is needed. Define reservation timing, ordering, duplicate handling, DLQ/replay, and customer-visible pending state. A queue adds eventual consistency and operational cost.
34. **Would you split this into microservices?** Not without independent scaling/ownership/deployment needs. The current atomic order-stock invariant is simple in one DB; splitting creates distributed transactions or saga complexity.

### Core CS

35. **Explain a deadlock and the four Coffman conditions.** Mutual exclusion, hold-and-wait, no preemption, circular wait. Sorting row locks avoids the circular ordering pattern in this reservation flow.
36. **What does an index cost?** Extra disk and cache, and maintenance on inserts/updates/deletes; it may slow writes. Add it when measured query patterns justify it.
37. **What is MVCC?** PostgreSQL keeps row versions so readers can see a consistent snapshot while writers create new versions; conflicting writes still coordinate/lock.
38. **Why are retries dangerous after a timeout?** The operation may have committed even if the reply was lost. Reuse idempotency key, use bounded retries with backoff and deadline.
39. **What is backpressure?** Preventing faster producers from overwhelming finite resources. Here cap request work, pool wait, thread queues, and upstream acceptance rather than queueing indefinitely.
40. **What is the difference between authentication and authorization?** Authentication establishes who the caller is; authorization decides whether that identity may perform a specific action on this product/order/tenant.

## 10. Practical labs (in increasing difficulty)

Do these in small branches or as written design exercises. Add tests when changing behavior; the existing suite already distinguishes mocked unit tests from real PostgreSQL integration tests.

1. Draw the ERD and all state transitions from memory.
2. Write the exact SQL equivalent of stock reservation and explain its row count.
3. Manually trace the two-buyer/one-unit interleaving and the same-key race.
4. Add validation/design for `from <= to`, `page >= 0`, and `1 <= size <= 100`.
5. Choose a duplicate-line policy and make canonical hashing match it.
6. Guard price × quantity and total accumulation against overflow.
7. Add authenticated order ownership and product-admin authorization in a design proposal; then implement with security tests if ready.
8. Decide whether paid orders can be cancelled; model refund outcome states and describe provider webhook deduplication.
9. Change search ordering to `(created_at DESC, id DESC)` and propose a matching migration; explain cursor tokens.
10. Design an inventory ledger and reconciliation query that compares current stock with reserved/sold/released movements.
11. Run a load test in an isolated database, record latency percentiles, error rate, pool saturation, and explain bottlenecks.
12. Write a production readiness review with threat model, SLOs, alerting, backups, restore drill, and incident playbook.

## 11. Interview answer framework and self-assessment

For a design question, use this sequence:

1. Clarify actors, traffic, correctness, latency and availability needs.
2. State invariants and failure semantics before selecting components.
3. Estimate throughput, storage, hot keys, and connection/partition limits.
4. Draw API, data model, and a normal write/read path.
5. Walk through concurrent requests, retries, timeout-after-commit, and partial failure.
6. Explain schema/indexes, transaction boundaries, and consistency tradeoffs.
7. Add auth, rate limiting, observability, deployment, backup, and recovery.
8. Name what you would defer and what evidence would trigger the next scaling step.

Score yourself 0–2 in each area: 0 = cannot explain, 1 = explain with prompts, 2 = clear explanation plus tradeoff/failure case. Areas: code walkthrough, HTTP/REST, Spring/JPA, SQL/schema/indexes, transaction/concurrency, idempotency, security, distributed payment extension, capacity/operations, core CS. Repeat weak areas until you can score at least 16/20, with no zero in security or transaction/concurrency.

## 12. Reference topics and next steps

Use official Java, Spring Boot, Spring Data JPA, PostgreSQL, HTTP, and OWASP documentation alongside a structured course. For books, useful subjects include database systems, operating systems, computer networking, and distributed systems. Prefer learning the concept and then finding its exact expression in this project over memorizing interview phrases.

Start today: draw the architecture and order state machine, read `OrderService.place`, and explain why the SQL reservation is safe under concurrency. Then answer questions 6, 13, 27, and 35 aloud. Those four reveal the most important gaps in this project’s design understanding.
