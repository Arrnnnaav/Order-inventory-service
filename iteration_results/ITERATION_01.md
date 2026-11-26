# Iteration 1 — Boundary validation on search and Idempotency-Key

Project: order-inventory-service
Date: 2026-11-26

## Research

`docs/PROJECT_STUDY_GUIDE.md`'s own risk review (section 5, "High priority
before exposing this beyond a trusted local environment") already named
this gap precisely: `size` was only capped above (`Math.min(size, 100)` in
`OrderService.search`), so a negative `page` or `size` reaches
`PageRequest.of(page, size)` and throws an unhandled `IllegalArgumentException`
→ generic 500 instead of a stable 400. `from > to` was silently accepted
(just returns an empty/odd slice). The `Idempotency-Key` header had no
length or blankness check.

First attempt used `@Validated` on the controller class plus
`@Min`/`@Max`/`@NotBlank`/`@Size` on the `@RequestParam`/`@RequestHeader`
parameters — the idiomatic Spring approach. Running the new tests against
the existing `OrderControllerTest` (which uses
`MockMvcBuilders.standaloneSetup()`, not a full `@SpringBootTest` context)
immediately exposed a real gap in the test harness itself: standalone
MockMvc never applies the `MethodValidationPostProcessor` AOP proxy that
makes `@Validated` method-parameter constraints fire — the annotations
would do nothing there even though they'd work in the real running app. A
request with `page=-1` sailed straight through to the mocked service,
which returned `null`, producing a `NullPointerException` instead of the
intended 400. Confirmed the real exception type is
`org.springframework.web.method.annotation.HandlerMethodValidationException`
(Spring 6.1+/Boot 3.2+, not the older `ConstraintViolationException`) by
reading `spring-web`/`spring-context` 7.0.9's actual class files — not
guessed.

Given this test rig can't exercise that path, switched to explicit manual
checks in the controller method bodies instead: fewer moving parts, no
dependency on Spring's AOP wiring, and actually provable in the test suite
that exists.

## What changed

- `OrderController.place()`: rejects a blank `Idempotency-Key` or one over
  100 characters (matching the existing `customerId` `@Size(max=100)`
  convention) with a new `Errors.BadRequest`.
- `OrderController.search()`: rejects `page < 0`, `size` outside `[1,100]`,
  and `from.isAfter(to)` (a dedicated `Errors.InvalidRange`) before calling
  the service — all as 400s instead of reaching `PageRequest.of()` or
  silently returning odd results.
- `Errors.java`: added `BadRequest` (generic parameter-bound violations)
  and `InvalidRange` (the from/to cross-field case, kept distinct since
  it's a different, more specific condition).
- `ApiExceptionHandler.java`: maps both to 400 (`validation_failed` /
  `invalid_range`).

## Test results

```
./mvnw.cmd test -Dtest=OrderControllerTest  → 8 passed (4 new: blank key,
  negative page, size>100, from-after-to) — all 3 new negative cases
  previously threw an unhandled NPE through the mocked service, confirming
  they were real gaps, not already covered.

./mvnw.cmd test (full suite)  → 28 passed, 0 failed (was 24)
```

## Left for you (flagged, not guessed)

- The study guide's other high-priority items (no auth/authorization,
  default DB credentials bound on all interfaces) are deployment/ops
  concerns, not something to silently bolt on without a decision on what
  identity model this service should use — left for a future iteration or
  your explicit direction.
