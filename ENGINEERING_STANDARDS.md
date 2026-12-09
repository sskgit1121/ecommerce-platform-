# Engineering Standards — SSK E-Commerce Platform

How this codebase is organized, which patterns it uses, and the rules every
contributor must follow so the platform stays identical and maintainable across
services. Read `ARCHITECTURE.md` for the runtime/request-flow view, `TECHNOLOGY_DECISIONS.md`
for why each technology was chosen (and what was rejected), and this document
is the *authoring* guide.

---

## 1. Design Principles

1. **Uniform module shape** — every business service is structurally identical:
   `controller / service / repository / model / dto` (+ `client` and `config`
   only where needed). If a service deviates, it is a bug.
2. **Shared concerns live in `common-security`** — never re-implement JWT
   decoding, tenant context, exception mapping, or API envelopes inside a service.
3. **Tenant isolation is structural, not optional** — every entity carries
   `tenant_id`, every repository finder is tenant-scoped, every write goes through
   `TenantContext`. There is no "global" data path.
4. **Fail fast at the boundary** — bean validation on DTOs, domain exceptions in
   services, one `@RestControllerAdvice` maps everything to HTTP.
5. **Compensate, don't pretend** — cross-service work uses the saga pattern with
   explicit compensation; never leave a downstream side effect unreversed.
6. **Stateless services** — no session state, no local caches of record; all
   state in Postgres, all coordination through tokens/headers.

## 2. Design Patterns in Use (catalog)

| Pattern | Where | Purpose |
|---|---|---|
| **Layered architecture** | every `*-service` | controller → service → repository; DTOs cross the boundary, entities never leave the service layer |
| **Repository** | `*/repository/*Repository.java` | Spring Data JPA; only tenant-scoped finders are exposed |
| **DTO / Anti-Corruption Layer** | `*/dto/*Request|*Response` | Java `record`s with Jakarta validation; entities never serialized to clients |
| **Tenant Filter (Hibernate `@Filter`)** | `model/*` entities | SQL-level tenant scoping — a forgotten `WHERE` clause cannot leak data |
| **Guard / `@PrePersist` invariant** | entity `autoAssignTenantContext()` | stamps `tenantId` from context, rejects cross-tenant writes |
| **ThreadLocal context + Servlet filter** | `TenantContext`, `TenantIdentifierFilter` | propagates `tenant_id` from the validated JWT through the call chain; cleared in `finally` |
| **Chain of Responsibility (security filters)** | `BearerTokenAuthenticationFilter` → `InternalServiceTokenFilter` → `TenantIdentifierFilter` → `@PreAuthorize` | authentication → service-identity merge → tenant binding → authorization |
| **Strategy / Hybrid decoder** | `DelegatingJwtDecoder`, `JwtSecuritySupport` | HS256 + RS256/JWKS in one validator used by every service and the gateway |
| **Saga + Compensation** | `OrderServiceImpl.placeOrder` | inventory deduct → payment → persist → fulfill; payment failure restores stock, save failure refunds payment **and** restores stock |
| **Circuit Breaker + Retry** | Resilience4j on `placeOrder` Feign path | `inventoryServiceBreaker`, `orderRetry`; domain exceptions bypass the fallback (`ignoreExceptions`) so business errors keep their real status codes |
| **Fallback** | `inventoryFallback` | returns `202 DELAYED` only for infrastructure outages; rethrows `NotFound/BadRequest/Conflict` |
| **Anti-Corruption via internal token** | `InternalServiceTokenFilter` + `FeignAuthRelayConfig` | service-to-service calls carry `X-Internal-Service-Token`, gaining `internal:service` authority *inside the user's tenant scope* |
| **Domain exceptions → HTTP mapping** | `com.ssk.exception.*` + `GlobalExceptionHandler` | `NotFound`→404, `BadRequest`→400, `Conflict`→409, generic→500 (message never leaked) |
| **State machine (approval workflow)** | `ReturnCase` PENDING→APPROVED/REJECTED | manual transitions guarded by status checks; swap for Camunda/Flowable if BPMN is needed |
| **Rule-driven pricing** | `DiscountRule` + `resolveDiscountPercent` | tenant-configurable discount rules evaluated per order; best-match wins |
| **Report generation** | `ReportService` (OpenPDF) | on-demand tenant-scoped PDF export |
| **Auto-configuration** | `CommonSecurityAutoConfiguration`, `CommonJpaAutoConfiguration` | `common-security` activates on classpath — services get security/JPA wiring with zero config |
| **Gateway edge auth + rate limiting** | `api-gateway` `SecurityConfig`, `RequestRateLimiter` | JWT validated once at the edge; Redis-backed per-user rate limits |

## 3. 12-Factor App Compliance

| Factor | Status | Evidence |
|---|---|---|
| I. Codebase | ✅ | single git repo, one commit builds all modules (`mvn17 install`) |
| II. Dependencies | ✅ | all deps declared in module `pom.xml`s; nothing relies on system libs |
| III. Config | ✅ | every setting is `${ENV_VAR:default}` in `application.yml`; secrets only via env (`JWT_SECRET_KEY`, `INTERNAL_SERVICE_TOKEN`, `TENANT_INVITE_KEY_*`, `DB_*`, `REDIS_*`) — `.env` is git-ignored, `.env.example` documents keys |
| IV. Backing services | ✅ | Postgres/Mongo/Redis/Kafka/Eureka attached as resources via URL/credentials, swappable by env |
| V. Build/release/run | ✅ | `mvn package` → runnable jar; `spring-boot:run` for dev; Dockerfile + compose for release |
| VI. Processes | ✅ | services are stateless; `TenantContext` is per-request ThreadLocal, never shared |
| VII. Port binding | ✅ | self-contained embedded Tomcat; `PORT`/`SERVER_PORT` env override |
| VIII. Concurrency | ✅ | scale-out via Eureka + `lb://` routing; no sticky state |
| IX. Disposability | ✅ | `server.shutdown: graceful` in every service; fast startup, no in-memory record stores (all JPA now) |
| X. Dev/prod parity | ✅ | same jar + same env-var contract locally and in compose |
| XI. Logs | ⚠️ | SLF4J/Logback stdout logging everywhere; structured JSON logging not yet enabled — treat as the one open item |
| XII. Admin processes | ✅ | schema/seed via `schema.sql` + `ddl-auto=update`; one-off tasks are plain `main`/repository calls |

## 4. Module Blueprint — how to add a service or endpoint

**New service** (copy the nearest sibling — e.g. `payment-service`):

1. Create `<name>-service` Maven module; depend on `common-security`,
   `spring-boot-starter-web`, `data-jpa`, `postgresql`,
   `oauth2-resource-server`, `eureka-client`.
2. Packages: `com.ssk.<name>.{controller,service,repository,model,dto}` (+ `client`
   if it calls others).
3. Entity: `@Entity` + `@Table("t_<name>s")` + `@Filter(name="tenantFilter")` +
   `@PrePersist` tenant guard (copy `Order.java` — **do not** redeclare
   `@FilterDef`; it lives once per persistence unit).
4. Repository: `JpaRepository` with **only** `…AndTenantId` finders.
5. Controller: `@RequestMapping("/api/<name>")`, `@Valid` bodies, and
   `@PreAuthorize("hasAnyAuthority('<domain>:read|write', 'internal:service')")`
   on **every** method.
6. Service impl: `@Service`, `@Transactional` on writes, `@Transactional(readOnly=true)`
   on reads; throw `NotFound/BadRequest/ConflictException` — never
   `NoSuchElementException`/`IllegalArgumentException` for domain errors.
7. `application.yml`: `server.port`, `spring.application.name`, datasource
   `${DB_URL:jdbc:postgresql://localhost:5432/<name>_db}`, JWK URI, Eureka.
8. Register: add module to root `pom.xml` `<modules>`, add DB to
   `docker/init-databases.sql`, add service + `DB_*` env to `docker-compose.yml`,
   add gateway route in `api-gateway/application.yml`, add `{domain}:read/write`
   permissions + role grants in `auth-service/schema.sql`.
9. Update `ARCHITECTURE.md`.

**New endpoint in an existing service:** DTO record with Jakarta constraints →
service method (transactional, domain exceptions) → controller method with
`@PreAuthorize` → document in `ARCHITECTURE.md`.

## 5. Coding Conventions (checklist)

- Java 17, records for DTOs, constructor injection only (no `@Autowired` fields).
- API envelope is always `ApiResponse<T>` / `ApiErrorResponse` — never return
  raw objects or `ResponseEntity` bodies of other shapes.
- IDs: UUID strings for customer/payment/shipping/notification; `Long` identity
  for order/inventory/discount-rule/return-case.
- Timestamps: `Instant` (UTC) on new entities.
- No `System.out.println`, no swallowed exceptions — log via SLF4J; compensation
  failures are `log.error`, deferred fulfillment is `log.warn`.
- Never commit secrets; `.env` stays local.
- Keep `common-security` servlet-only — the gateway (WebFlux) has its own
  `SecurityConfig`; don't try to share the servlet filters there.

## 6. Known Gaps (honest list)

- **Test coverage is thin** — only `OrderServiceTest` + one common-security test;
  add service-level tests when touching business logic.
- **Kafka/Stream configured but unused** — wire `InventoryEvent`-style events
  when async decoupling is needed.
- **`config-server` optional** — services run fine without it.
- **Rate limiting covers 2 of 9 gateway routes** — extend `RequestRateLimiter`
  filters as needed.
- **JSON structured logging** not enabled (12-factor XI partial).
- **No distributed tracing** (Micrometer/Zipkin) — worth adding for saga debugging.

## 7. Naming Conventions (enforced)

One term per concept, everywhere — controller, service, entity, variable:

- **Domain term is `inventory`** (entity/table `t_inventory`) — never "stock"
  in identifiers. Exception: the English word "stock" is fine in log messages
  and docs prose.
- **CRUD verbs:** `createX`, `getXById`, `getAllXs`, `updateX`, `deleteX`.
  Business verbs allowed where they carry meaning (`placeOrder`,
  `processPayment`, `refundPayment`, `deductInventory`, `approveReturn`).
- **No abbreviations in identifiers:** `skuCode` (not `sku`), `quantity`
  (not `qty`), `tenantId` (not `tid`).
- **Async jobs:** entity `XxxJob` → methods `createXxxJob`,
  `getXxxJobStatus`, `getXxxJobHistory`, `downloadXxxJob`.
- **Holds:** entity `InventoryHold` → `createInventoryHold`,
  `confirmInventoryHold`, `releaseInventoryHold`, `getAllInventoryHolds`.
- **Rule engine:** entity `DiscountRule` → `createDiscountRule`,
  `getAllDiscountRules`, `deactivateDiscountRule` (never bare `Rule`).
- **Class suffixes:** `*Controller`, `*Service`/`*ServiceImpl`,
  `*Repository`, `*Request`/`*Response` DTOs in `dto/`, entities in `model/`.
- **Schedulers/workers:** `<Domain>SchedulerConfig` (bean wiring) +
  `<Domain>ExpiryService|Processor` (scan) + `<Domain>Worker` (per-item
  `REQUIRES_NEW` transaction).
- **No "Mock"/"Test"/"Temp" names in production code** — `AuthController`
  (was `MockAuthController`), `/login/mock` endpoint path is the only
  remaining mock reference (deliberate dev-login route).
