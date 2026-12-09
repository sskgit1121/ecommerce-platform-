# Technology Decisions (ADRs)

Why each technology in this platform was chosen, which problem it solves, and
which alternatives were deliberately rejected. Update this file whenever a
significant technology choice changes — it is the "why" behind
`ARCHITECTURE.md` (what) and `ENGINEERING_STANDARDS.md` (how).

Format: **Decision → Problem → Why this → Why not the alternatives.**

---

## 1. Language & Framework

### Java 17 + Spring Boot 3.3
- **Problem:** enterprise e-commerce needs mature libraries for security,
  transactions, validation, and integration — capabilities that would have to be
  built from scratch in lighter languages.
- **Why:** Spring ecosystem provides battle-tested solutions (Security, Data JPA,
  Cloud, Resilience4j) with minimal code; Java's static typing + records suit
  large team maintenance.
- **Why not Go:** Go is excellent for edge proxies and high-throughput services,
  but lacks the equivalent integrated stack for JPA-style data access, declarative
  security, and enterprise middleware. Go remains an option *only* if gateway
  throughput ever becomes a measured bottleneck (see §10).
- **Why not Kotlin/Scala:** smaller hiring pool and ecosystem for enterprise
  Spring workloads; Java 17 records already give most of Kotlin's ergonomics.

## 2. Microservices Topology

### Spring Cloud microservices + Eureka discovery
- **Problem:** independent scaling and deployment of bounded contexts
  (catalog, orders, payments, shipping…).
- **Why Eureka:** zero-config service registry built into Spring Cloud; services
  self-register and resolve each other by name (`lb://`, Feign `name=`).
- **Why not Kubernetes DNS / Consul:** Consul adds an operational dependency for
  no current benefit; K8s DNS assumes a K8s deployment we don't have yet.
  Migration path: swap `defaultZone` — code unchanged.

### Spring Cloud Gateway (WebFlux) at the edge
- **Problem:** single entry point for auth, routing, rate limiting.
- **Why:** reactive/non-blocking, integrates with Eureka load balancing and
  Redis rate limiter; same JVM ecosystem as the services.
- **Why not nginx/Envoy now:** they excel at extreme RPS, but add operational
  surface and duplicate the security logic we already centralized. Revisit only
  with gateway CPU/memory metrics proving the need.

### Spring Cloud OpenFeign for service calls
- **Problem:** order saga must call inventory/payment/shipping/notification.
- **Why:** declarative HTTP clients — interfaces with annotations, integrates
  with load balancing and Resilience4j.
- **Why not RestTemplate/WebClient:** Feign is less code and standard in Spring
  Cloud; WebClient is reactive and unnecessary for our request-scoped calls.

## 3. Data Layer

### PostgreSQL — one database per service
- **Problem:** strong consistency for orders/payments/inventory; relational
  integrity for auth roles/permissions.
- **Why per-service DBs:** true bounded-context isolation — a service can change
  its schema without breaking others; failure domains are separated.
- **Why not a shared database:** shared schemas recreate distributed-monolith
  coupling and make independent deployment impossible.
- **Why not MongoDB everywhere:** payments/orders/inventory need ACID
  transactions and relational constraints; Mongo fits only genuinely
  document-shaped data — which is why `product-service` uses it (see below).

### MongoDB for product catalog only
- **Problem:** product attributes vary by category (JSON-friendly).
- **Why:** flexible schema + `@CompoundIndex(tenant_id, sku_code, unique)` gives
  tenant-scoped uniqueness natively.
- **Why not Postgres for products too:** uniformity was considered, but catalog
  documents genuinely benefit from schemaless attributes; keeping both
  datastores also proves the platform is datastore-agnostic.

### Spring Data JPA + Hibernate `@Filter` for tenancy
- **Problem:** tenant isolation must be impossible to forget — a missing
  `WHERE tenant_id` must not leak data.
- **Why `@Filter`:** SQL-level enforcement — every query is rewritten
  automatically; combined with tenant-scoped repository finders (defense in
  depth) and `@PrePersist` write guards.
- **Why not discriminator column / schema-per-tenant / DB-per-tenant:**
  discriminator still relies on developers adding the predicate; schema/db-per-
  tenant multiplies operational cost by tenant count. `@Filter` gives the same
  isolation at near-zero overhead.

### `ddl-auto=update` instead of a migration tool (for now)
- **Problem:** rapid iteration without migration boilerplate.
- **Why:** acceptable at this stage; Hibernate evolves schemas automatically.
- **Why not Flyway/Liquibase yet:** for production with real data, switch to
  versioned migrations — `update` can't express data migrations or rollbacks.
  This is a deliberate, documented shortcut, not the end state.

## 4. Security

### Spring Security + JWT (HS256 + RS256 hybrid)
- **Problem:** stateless authentication across independently deployed services.
- **Why JWT:** services validate tokens locally via JWKS — no session store, no
  auth round-trip per request; `tenant_id`/`roles`/`permissions` claims carry
  everything needed downstream.
- **Why RS256 option:** asymmetric signing lets auth-service hold the private
  key while every other service verifies with the public JWKS — proper key
  separation for production.
- **Why not session cookies / OAuth2 server:** sessions don't scale
  horizontally; a full OAuth2/OIDC provider (Keycloak) is the upgrade path if
  external IdP integration is needed — our JWT contract maps cleanly onto it.

### Invite-key tenant provisioning + first-user-owner
- **Problem:** public registration must not allow self-asserted tenants.
- **Why invite keys:** simple, fail-closed, per-tenant secrets — first registrant
  becomes `ROLE_TENANT_ADMIN`, later users get worker roles.
- **Why not admin-provisioned tenants only:** invite keys allow self-serve shop
  onboarding while keeping the trust boundary; upgrade path is SCIM/admin APIs.

### `@PreAuthorize` authority checks + `internal:service` token
- **Problem:** workers need permission-scoped access; the order saga must call
  payment/shipping internally regardless of the user's role.
- **Why:** fine-grained `{domain}:read|write` permissions from the JWT;
  `X-Internal-Service-Token` adds an internal authority *inside* the user's
  tenant scope — saga calls aren't blocked by worker permissions but can never
  cross tenants.
- **Why not mTLS/service mesh:** correct long-term answer at scale, but heavy
  infra (Istio/Linkerd) for current needs; the shared-secret token gives 80% of
  the benefit now.

### TLS termination at the gateway (implemented)
- **Problem:** all traffic was plain HTTP — JWTs, credentials, and customer
  PII traveled cleartext.
- **Why gateway-level TLS:** one `server.ssl.*` config encrypts client→edge
  traffic (the hop that crosses untrusted networks). Self-signed PKCS12 dev
  cert bundled; `GATEWAY_SSL_*` env vars swap in a real cert for prod.
- **Honest scope:** gateway→service hops remain HTTP inside the cluster
  boundary — that's the mTLS/service-mesh item deferred above. Login
  credentials also moved from URL query params to a JSON body so passwords
  never appear in access logs.

## 5. Consistency & Resilience

### Saga + compensation (not 2PC, not outbox yet)
- **Problem:** order placement spans inventory + payment + order + fulfillment.
- **Why saga:** services own their databases — distributed transactions (2PC)
  are slow and fragile; compensation (refund + restock) is explicit and
  observable.
- **Why not outbox/event-sourcing now:** correct eventual-consistency design,
  but adds Kafka infrastructure dependency to the *write* path. Plan: move
  fulfillment (shipment/notification) to Kafka events first — reads become
  async, commands stay synchronous.

### Resilience4j (`@Retry` + `@CircuitBreaker`) + Feign fallbacks
- **Problem:** downstream services fail or slow down; one failure must not
  cascade or freeze the caller.
- **Why:** declarative, battle-tested; `ignoreExceptions` keeps business errors
  (404/409) distinct from infrastructure failures (→ `202 DELAYED`).
- **Why not Hystrix:** discontinued; Resilience4j is its maintained successor.

### Hibernate `@Filter` + tenant-scoped finders (defense in depth)
- Covered in §3 — repeated here because it's the single most important
  correctness mechanism in the platform.

## 6. Business Capability Libraries

### OpenPDF for PDF reports
- **Problem:** tenant sales reports as downloadable PDFs.
- **Why:** lightweight, mature, no native deps, programmatic table API.
- **Why not Apache POI/iText:** POI is Excel-first; iText is AGPL/commercial —
  OpenPDF (LGPL, iText 2.x fork) avoids licensing issues. JasperReports is
  heavier than needed for tabular reports.

### Hand-rolled discount rules (DB + service) — not Drools (yet)
- **Problem:** tenant-configurable discounts/pricing rules.
- **Why custom:** rules are simple (SKU scope, min qty, % off); a `t_discount_rules`
  table + evaluation in `OrderServiceImpl` is fully sufficient and keeps rules
  tenant-isolated in the same DB.
- **Why not Drools/ Easy Rules now:** a rule engine earns its complexity when
  rules become combinatorial (member tier × day × card × category). When that
  day comes, rules move to a dedicated engine/service — the current model
  migrates cleanly.

### Return-approval state machine — not Camunda/Flowable (yet)
- **Problem:** returns need request → approve/reject workflow.
- **Why manual:** two-state transition with audit fields covers the requirement;
  Camunda adds an engine + BPMN tooling for workflows we don't have yet.
- **Upgrade path:** `ReturnCase.status` maps directly onto BPMN gateways if
  multi-step approvals (manager → finance → warehouse) are needed.

## 7. Infrastructure & Delivery

### Docker + docker-compose
- **Problem:** reproducible local/CI environments for Postgres, Mongo, Redis,
  Kafka, Eureka.
- **Why compose:** single-command full stack for dev/demo; production moves to
  orchestrated containers without code changes (12-factor).

### Maven multi-module + `common-security` shared library
- **Problem:** duplicated security/exception code across 8 services.
- **Why shared module:** one audited implementation of JWT validation, tenant
  context, exception mapping — changes propagate via version bump.
- **Why not a framework/gateway-only approach:** services must enforce auth
  independently (defense in depth — gateway can be bypassed internally).

### Kafka (provisioned, intentionally dormant)
- **Problem:** future async decoupling — order events, notifications, inventory
  sync, read-model updates.
- **Why deferred:** synchronous saga works correctly today; Kafka adds operational
  complexity (partitions, consumer groups, lag monitoring) that isn't needed
  until read:write ratio or fulfillment latency demands it.
- **Activation plan:** `InventoryEvent` DTO already exists; add `spring-kafka`,
  publish `OrderPlaced`/`PaymentCompleted`, move shipment+notification to
  consumers. This is the designated next architectural step.

## 8. Explicitly Rejected / Deferred

| Technology | Why not (now) |
|---|---|
| Go/Rust edge gateway | Premature — gateway isn't the bottleneck; polyglot tax too high |
| C#/.NET anywhere | Single-ecosystem consistency; no business need |
| 2PC / XA transactions | Fragile, slow, doesn't scale across services |
| API Gateway-only auth | Services must self-protect (internal calls bypass edge) |
| Session-based auth | Doesn't scale horizontally; JWT is stateless by design |
| Flyway/Liquibase | Needed for production data migrations — adopt before real data |
| Elasticsearch | Catalog search is fine on Mongo/Postgres at current volume |
| CQRS/Event Sourcing | Order aggregate is small; revisit if audit/history demands grow |
| Service mesh (Istio) | mTLS via token covers current need; mesh is heavy infra |
| Kubernetes | Compose suffices for current deployment target |

## 9. Decision Log

| Date | Decision | Status |
|---|---|---|
| 2026-12 | Per-service Postgres + Mongo for catalog | Active |
| 2026-12 | Hibernate `@Filter` tenant isolation | Active |
| 2026-12 | Invite-key tenant provisioning | Active |
| 2026-12 | Discount rules in DB (not Drools) | Active — revisit at rule complexity |
| 2026-12 | Return workflow as state machine | Active — Camunda if multi-step needed |
| 2026-12 | OpenPDF for reports | Active |
| 2026-12 | Kafka provisioned, not wired | Planned — next major step |
| TBD | Flyway/Liquibase migrations | Required before production data |
| TBD | Kafka event-driven fulfillment | Planned |
| TBD | Redis read caching | Planned for read-heavy paths |
| TBD | Micrometer/Prometheus/Grafana | Required for production observability |
