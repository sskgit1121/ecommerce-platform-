# Enterprise Concurrency, Caching, Messaging & Consistency Patterns

Status of each advanced capability in this platform: what exists, what doesn't,
when each becomes necessary, and how it would be implemented here. This is the
document that separates "writes code that works" from "designs systems that
survive production."

---

## 1. Java Concurrency Primitives

### `ConcurrentHashMap`, locks, race conditions
- **Status:** Not needed today — and that's correct, not a gap. Our services are
  request-scoped: each request gets its own thread, its own `TenantContext`, its
  own transaction. There is **no shared mutable in-memory state** to protect.
  (The only `ConcurrentHashMap` in the codebase is in `InMemoryTenantRepository`,
  a legacy leftover in `common-security` that JPA has replaced.)
- **When needed:** in-memory caches, rate-limit counters, single-instance
  aggregations, or any place where multiple threads touch the same object.
  That's exactly what the next two items provide — and when we add them, these
  primitives come with the libraries (Caffeine is concurrent, Kafka consumers
  are partitioned-serial).
- **The deeper point:** eliminating race conditions isn't about sprinkling
  `synchronized` — it's about **designing so races can't happen**: DB unique
  constraints (we added `uq_orders_tenant_idempotency`), tenant-scoped writes,
  idempotency keys, and partition-key affinity in Kafka. Senior engineers fix
  races at the data-model level; junior engineers wrap code in locks.

### `CompletableFuture` / parallel calls
- **Status:** Not used. Our saga is deliberately **sequential** — deduct stock
  *then* charge *then* persist — because order matters for compensation.
- **When needed:** independent downstream calls that can run in parallel
  (e.g., fetching product + customer + pricing rules simultaneously in
  `placeOrder`). That's a latency optimization (~one network RTT saved), worth
  doing when p99 latency matters — CompletableFuture or virtual threads make it
  clean.

### Java 21 Virtual Threads
- **Status:** Project runs Java 17 — virtual threads unavailable (and we don't
  need them: Tomcat thread pools handle our I/O-bound load fine).
- **When needed:** massive concurrency per instance — thousands of simultaneous
  blocked I/O calls (Feign/DB) per pod. Virtual threads would let one instance
  handle far more concurrent requests without thread-pool tuning. **Upgrade path:**
  Java 21 + `spring.threads.virtual.enabled=true` is a one-line change once we
  outgrow Tomcat's default pool sizing.

## 2. Multi-Tier Caching (Caffeine L1 + Redis L2)

- **Status:** **Partially implemented** — `TtlLruCache` (common-security) is a
  production-grade striped-lock TTL/LRU cache now used by order-service's
  `DiscountRuleCache` for tenant discount rules (L1, per-instance, ~5 min TTL,
  invalidated on rule create/delete). Redis remains gateway-rate-limit-only.
- **What `TtlLruCache` is:** `ConcurrentHashMap` + per-stripe `ReentrantLock`s
  (not one global lock) + access-ordered LRU eviction + per-entry TTL — the
  same structure as Caffeine's internals, small enough to audit in one file.
- **Still planned:** Redis L2 for cross-instance catalog caching. Rule remains:
  cache reads that are expensive AND tolerate staleness — catalog yes,
  stock/holds no.
- **The pattern when needed:**
  - **L1 (Caffeine):** in-JVM, nanosecond reads, per-instance — product catalog,
    tenant discount rules (they change rarely, read constantly).
  - **L2 (Redis):** shared across instances — session-like data, computed
    aggregates, catalog cache shared by all replicas.
  - **Stampede protection:** Caffeine's `refreshAfterWrite` / Redis
    `SET NX PX` locks so one expired key doesn't trigger 1,000 simultaneous DB
    queries (the "thundering herd").
  - **Invalidation:** versioned keys (`product:demo:v42`) or pub/sub invalidation
    events — never scan-and-delete.
- **Why not now:** caching without traffic data creates bugs (stale prices,
  oversold inventory). Rule: **cache reads that are expensive AND tolerate
  staleness** — catalog browsing yes, stock deduction no.
- **Priority:** first cache candidate = `GET /api/products` (Mongo, read-heavy,
  stale-tolerant). Inventory stays uncached — correctness beats speed there.

## 2b. Concurrency Patterns Implemented This Iteration

### Seat-hold / temporary stock reservation (BookMyShow pattern) — ✅ IMPLEMENTED
- `t_inventory_holds` + `heldQuantity` + `@Version` on `t_inventory`.
- `POST /api/v1/erp/inventory/hold/{sku}/{qty}?ttlSeconds=` reserves stock
  without deducting it; `available = quantity - heldQuantity` drives
  `GET /check` and hold creation.
- `POST /hold/{id}/confirm` deducts stock; `/release` frees it; expired holds
  are swept by a scheduler back to available.
- **Concurrency mechanism:** optimistic locking (`@Version`) with bounded
  retry (3 attempts) — chosen over `ReentrantLock`/`synchronized` because the
  contended resource is a DB row, not a JVM object; locks can't protect
  across instances, the version column can.
- **Verified live:** hold 4-of-10 → `check(8)=false`, `check(6)=true`;
  confirm → stock 10→7; double-confirm → 409; TTL expiry → `EXPIRED`,
  `heldQuantity` released automatically.

### Scheduler with tenant-safe expiry — ✅ IMPLEMENTED
- `SimpleTaskScheduler` (common-security): `PriorityBlockingQueue`-backed
  delayed/periodic task execution — the same structure as
  `ScheduledThreadPoolExecutor`, built from primitives for auditability.
- `InventoryHoldSchedulerConfig` sweeps every 30s; `InventoryHoldExpiryService` scans
  **without** tenant context (Hibernate filter disabled → sees all tenants),
  then `InventoryHoldExpiryWorker.expireOne` runs per-hold `REQUIRES_NEW`
  transactions with the correct tenant bound.
- **Subtle bug found & fixed during verification:** `TenantContext` was
  cleared in a `finally` *before* the transaction committed — entity
  `@PreUpdate` tenant guards fired during flush with a null tenant
  ("Cross-tenant data mutation"). Fix: clear via
  `TransactionSynchronization.afterCompletion` so context survives until
  commit. This is exactly the class of bug that only appears under real
  scheduling, not unit tests.

### Local pub/sub event bus (mini-Kafka) — ✅ IMPLEMENTED
- `LocalEventBus` (common-security): in-JVM topic → subscriber registry,
  synchronous dispatch, thread-safe. Used by order-service:
  `OrderPlacedEvent` → `OrderEventSubscriber` → notification Feign call;
  `ReturnDecidedEvent` published on approve/reject.
- **Honest scope:** this is *intra-process* messaging — it decouples
  order-service internals (business logic doesn't call NotificationClient
  directly) but does NOT distribute across services. Cross-service events
  remain the Kafka migration path (§3). When Kafka lands, `LocalEventBus`
  subscribers become `@KafkaListener`s behind the same topics — the
  producer code doesn't change.

### Async job / download-request pattern — ✅ IMPLEMENTED
- Ported the `packageDownloadRequest → packageDownloadStatus →
  packageDownloadHistory` flow into order-service as `/api/orders/reports/jobs`:
  `POST /jobs` (202 + `jobToken`) → scheduler builds artifact → `GET
  /jobs/{token}/status` poll → `GET /jobs/{token}/download`.
- `t_report_jobs` stores the artifact (`file_data` bytea) — our stand-in for
  the legacy S3 presigned URL; download is an authenticated endpoint instead.
- Processing uses phased `REQUIRES_NEW` transactions (claim → generate →
  complete/fail) so a bad artifact can't wedge a job in PROCESSING and each
  phase binds/clears `TenantContext` independently.
- **"Is the scheduler only one?"** Yes — deliberately. Each service owns a
  `SimpleTaskScheduler` bean only for work it owns (inventory: hold expiry;
  order: report jobs). No central scheduler service — that would reintroduce
  the shared-state coupling microservices exist to avoid.

### Wallet deadlock-safe transfer — ⏳ Not applicable yet
- No wallet/ledger domain exists in this platform. The pattern (ordered lock
  acquisition by account ID, or single-row atomic UPDATE) is documented for
  when a wallet feature is added — deadlock prevention is a *design-time*
  constraint, not a retrofit.

## 3. Kafka — Event Streaming at Enterprise Grade

- **Status:** Provisioned in docker-compose, **intentionally dormant** — no
  producers/consumers yet (see `TECHNOLOGY_DECISIONS.md` §7).
- **What "enterprise-grade" Kafka actually requires when we wire it:**
  - **Consumer groups:** each consumer service is a group; partitions distribute
    load — `order-events` partitioned by `tenant_id` keeps one tenant's events
    ordered while parallelizing across tenants.
  - **Partitioning strategy:** key = `tenantId` (or `orderNumber`) → ordering
    guarantees per order without global serialization.
  - **DLQ (Dead Letter Queue):** poison messages route to `<topic>.DLQ` after N
    retries — monitored, replayable, never blocking the partition.
  - **Replay:** consumers track offsets; reprocessing from an offset replays
    events — this is how you recover from a buggy consumer deploy.
  - **Idempotent consumers:** events may be delivered twice → consumers must be
    idempotent (upsert by event ID, not blind insert).
- **First use case (planned):** order saga fulfillment — `OrderPlaced` event →
  shipment-service and notification-service consume independently. Removes the
  synchronous Feign chain for fulfillment and fixes the "fulfillment failures
  only logged" gap.

## 4. Idempotency, Outbox & Saga

### Idempotency keys — ✅ **IMPLEMENTED NOW**
- **The problem it solves:** user double-clicks "Place Order" / client retries a
  timed-out request → two orders, two payments. This was a **real gap** — fixed:
  - `OrderRequest.idempotencyKey` (optional client-supplied key, e.g., UUID per
    checkout attempt)
  - `t_orders.idempotency_key` + **DB unique constraint**
    `uq_orders_tenant_idempotency(tenant_id, idempotency_key)` — the database,
    not application code, is the final arbiter under concurrency
  - Repeat request with same key → returns the **existing** order (200/201 with
    "Duplicate request" message), no second saga runs
  - Race-safe: even if two identical requests arrive simultaneously, the unique
    constraint lets exactly one win; the loser returns the winner's order
- **Payment side:** already covered — `processPayment` rejects a second payment
  for the same `orderNumber` (409), and `orderNumber` is generated per order.
- **Pattern rule:** idempotency keys belong on every non-safe client-facing POST
  that creates money/state side effects.

### Outbox Pattern — ⏳ Planned (not yet)
- **The problem:** "save order to DB" and "publish OrderPlaced event" can't be
  atomic — a crash between them loses the event.
- **The pattern:** write the event to an `outbox` table **in the same DB
  transaction** as the business write; a relay process publishes to Kafka and
  marks it sent. Guarantees at-least-once delivery without dual writes.
- **When needed:** the moment Kafka events carry business-critical side effects
  (shipment creation, notifications). Add `t_outbox` to order-service then.

### Saga Pattern — ✅ Implemented
- `placeOrder`: inventory deduct → payment → persist → fulfill, with
  compensation (refund + restock) on failure at each step. Business errors
  bypass the circuit breaker so clients get real status codes.
- **Choreography vs orchestration:** ours is **orchestrated** (order-service
  commands each step). At higher complexity, choreography (services react to
  events) scales better — that's the Kafka migration path.

## 5. Why This Separates Engineering Levels

The gap between a ₹12 LPA and ₹36 LPA engineer isn't syntax — it's that the
senior engineer asks *"what happens when this runs a million times, twice, or
zero times?"* before writing a line:

| Junior approach | Senior approach (this platform) |
|---|---|
| `if` checks for duplicates | DB unique constraints + idempotency keys |
| try/catch everywhere | Domain exceptions → one global handler |
| Shared DB, hope for the best | Per-service DBs + tenant filters impossible to bypass |
| Sync everything | Saga with compensation; async only where consistency allows |
| Add cache when slow | Cache only stale-tolerant reads; stampede-proof |
| Locks around shared state | Design so shared mutable state doesn't exist |
| Kafka = "send a message" | Consumer groups, partition keys, DLQ, replay, idempotent consumers |

Every item above that says "planned" has a documented trigger condition — that's
what makes it enterprise engineering rather than resume-driven development.
