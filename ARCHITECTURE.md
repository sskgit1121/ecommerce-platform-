# SSK E-Commerce Platform — Architecture & API Documentation

Multi-tenant, microservices-based e-commerce platform. A **tenant** represents a
shop/company; each tenant's data is fully isolated from every other tenant's.

---

## 1. Technology Stack

| Layer | Technology |
|---|---|
| Language / Runtime | Java 17 |
| Framework | Spring Boot 3.3.4, Spring Cloud (2024.x line) |
| Build | Maven multi-module (`mvnw` / `mvn17.cmd` on Windows) |
| API style | REST + JSON, OpenFeign for service-to-service calls |
| API Gateway | Spring Cloud Gateway (WebFlux, reactive) |
| Service Discovery | Netflix Eureka (`service-registry`, port 8761) |
| Config | Spring Cloud Config Server (port 8888, present but optional) |
| Databases | PostgreSQL (auth, order, inventory, product, customer, payment, shipping, notification), MongoDB (available for document use) |
| Cache / Rate limiting | Redis (gateway `RequestRateLimiter`) |
| Messaging | Kafka / Spring Cloud Stream (configured, currently unused) |
| Security | Spring Security 6, JWT (HS256 symmetric + RS256 asymmetric via JWKS), `@PreAuthorize` authority checks |
| Resilience | Resilience4j (`@Retry`, `@CircuitBreaker`), Feign fallbacks |
| Shared library | `common-security` module — JWT validation, tenant context, exception handling, internal service token |
| Containers | Docker + docker-compose (Postgres, Mongo, Redis, Kafka, Eureka) |

---

## 2. Architecture

### 2.1 Module / Service Map

| Module | Port | Responsibility | Datastore |
|---|---|---|---|
| `api-gateway` | 8080 | Edge routing, JWT validation, rate limiting | Redis (rate limiter) |
| `service-registry` | 8761 | Eureka discovery server | — |
| `config-server` | 8888 | Centralized configuration (optional) | — |
| `auth-service` | 8081 | Registration, login (HS256/RS256), roles & permissions, JWKS | PostgreSQL `auth_db` |
| `product-service` | 8083 | Product catalog CRUD | PostgreSQL `product_db` |
| `customer-service` | 8082 | Customer profiles CRUD | PostgreSQL `customer_db` |
| `inventory-service` | 8086 | Stock levels, deduct/restore/adjust | PostgreSQL `inventory_db` |
| `order-service` | 8084 | Order placement saga, order queries | PostgreSQL `order_db` |
| `payment-service` | 8085 | Payment processing & refunds | PostgreSQL `payment_db` |
| `shipping-service` | 8087 | Shipment creation & status tracking | PostgreSQL `shipping_db` |
| `notification-service` | 8088 | Notification dispatch & history | PostgreSQL `notification_db` |
| `common-security` | — | Shared servlet security: JWT decoder, `TenantIdentifierFilter`, `InternalServiceTokenFilter`, `GlobalExceptionHandler`, domain exceptions | — |

### 2.2 Request Flow

```
Client ──► api-gateway :8080
            │  1. Edge JWT validation (SecurityWebFilterChain)
            │  2. Route match + optional RequestRateLimiter (Redis)
            ▼
        target service :808x
            │  3. BearerTokenAuthenticationFilter — validates JWT (HS256 or RS256 via JWKS)
            │     → authorities = roles + permissions claims
            │  4. TenantIdentifierFilter — reads `tenant_id` claim → TenantContext (ThreadLocal)
            │  5. InternalServiceTokenFilter — if X-Internal-Service-Token matches shared secret,
            │     merges `internal:service` authority (used by order-service Feign calls)
            │  6. @PreAuthorize per endpoint
            │  7. Service → JPA repository with Hibernate `tenantFilter` (@Filter tenantFilter)
            │     → every query is automatically scoped to TenantContext.tenantId
            ▼
        PostgreSQL (per-service database, tenant_id column on every row)
```

### 2.3 Multi-Tenancy Model

- **Tenant = shop/company.** The `tenant_id` JWT claim is the isolation boundary.
- `TenantIdentifierFilter` extracts `tenant_id` **only from the validated JWT** —
  clients cannot supply or override it; no request DTO accepts a tenant ID.
- `TenantContext` is a `ThreadLocal`, always cleared in a `finally` block.
- Every JPA entity has a Hibernate `@Filter(name = "tenantFilter")` plus a
  `@PrePersist` guard that stamps `tenantId` from context and rejects cross-tenant
  writes. Every repository exposes **only tenant-scoped finders**
  (`findByIdAndTenantId`, `findAllByTenantId`, `findByOrderNumberAndTenantId`, …).
- Result: tenant A sees only tenant A's rows; cross-tenant reads return 404/empty.

### 2.4 Roles, Permissions & Access Model

Permissions follow `{domain}:read` / `{domain}:write` for domains:
`customer, inventory, notification, order, payment, product, shipment`.

| Role | Granted permissions |
|---|---|
| `ROLE_TENANT_ADMIN` (owner) | **All** permissions — assigned to the **first** user registered in a tenant |
| `ROLE_USER` (default worker) | All `:read` + `order:write`, `product:write`, `inventory:write` |
| `ROLE_CASHIER` | All `:read` + `order:write`, `payment:write`, `customer:write` |
| `ROLE_STOCK_CLERK` | All `:read` + `product:write`, `inventory:write` |

- **Tenant provisioning:** registration requires a per-tenant **invite key**
  (`app.tenants.invite-keys.<tenantId>`, env `TENANT_INVITE_KEY_<TENANT>`).
  Unknown tenant or wrong key → `400`. No invite configured → nobody can register
  (fail-closed). Comparison is constant-time.
- **Role at registration:** optional `role` field accepts only worker roles;
  self-assigning `ROLE_TENANT_ADMIN` → `400 "Admin role cannot be self-assigned"`.
- **Internal service calls:** order-service's saga calls carry
  `X-Internal-Service-Token` (shared secret `INTERNAL_SERVICE_TOKEN`), which adds
  the `internal:service` authority on top of the user's JWT — saga steps bypass
  worker permissions but remain inside the user's tenant scope.

### 2.5 Order Placement Saga (order-service)

`POST /api/orders` executes a synchronous saga:

0. **Pricing** — tenant-scoped `DiscountRule`s (`t_discount_rules`) are evaluated:
   active rules matching the SKU (or SKU-agnostic) with `quantity >= minQuantity`
   apply; the **highest** `discountPercent` wins. `totalPrice = subtotal × (1 − pct/100)`
   and the applied percent is stored on the order (`discount_percent`) and returned
   in `OrderResponse.discountPercent`.
1. **Inventory** — `POST /api/v1/erp/inventory/deduct/{skuCode}/{qty}` (Feign + Resilience4j retry/circuit-breaker)
2. **Payment** — `POST /api/payments/process`
3. **Persist order** — `orderRepository.save()`
4. **Fulfillment (async-ish, failures logged)** — `POST /api/shipping`, `POST /api/notifications`

Compensation: if payment fails → `restore` inventory; if order save fails after
payment → `POST /api/payments/{orderNumber}/refund` **and** inventory restore.
Domain errors (`NotFound/BadRequest/Conflict`) bypass the circuit-breaker fallback
(`ignoreExceptions`) so business failures return real status codes, not `202 DELAYED`.

---

## 3. Standard Response & Error Format

Success envelope (`ApiResponse<T>`):

```json
{ "status": 200, "data": { "message": "OK", "result": { ... } } }
```

`201` uses `"Created"`-style messages per endpoint. Lists return `result: [...]`.

Error envelope (`ApiErrorResponse`):

```json
{
  "status": 400,
  "error": {
    "message": "Validation failed",
    "details": {
      "error": "Bad Request",
      "path": "/api/orders",
      "timestamp": "2026-12-03T03:57:54Z",
      "fieldErrors": { "skuCode": "SKU code is required" }
    }
  }
}
```

### HTTP status mapping (`GlobalExceptionHandler`)

| Condition | Status |
|---|---|
| `MethodArgumentNotValidException` (bean validation) | 400 + `fieldErrors` |
| `BadRequestException` | 400 |
| `NotFoundException`, `NoSuchElementException` | 404 |
| `ConflictException` | 409 |
| `AccessDeniedException`, missing authority | 403 |
| Unauthenticated / missing/invalid JWT | 401 |
| Anything else | 500 — **generic "Internal server error"**, real exception logged server-side only |

Business-error semantics used across services:
- duplicate SKU / duplicate customer email / user exists / non-refundable payment / out-of-stock → **409**
- unknown entity or cross-tenant ID → **404**
- invalid enum/status transition, bad input → **400**

---

## 4. Authentication Endpoints — `auth-service` (:8081)

Base path `/api/v1/auth` — **public** (no JWT required). Rate-limited at gateway.

### `POST /api/v1/auth/register`
Register a user. First registrant in a tenant becomes `ROLE_TENANT_ADMIN`.

**Body (`RegisterRequest`):**

| Field | Type | Validation |
|---|---|---|
| `username` | string | required, valid email format |
| `tenantId` | string | required — must have a configured invite key |
| `password` | string | required, min 6 chars (BCrypt-hashed) |
| `inviteKey` | string | required — must match tenant's configured key |
| `role` | string | optional — `ROLE_USER` \| `ROLE_CASHIER` \| `ROLE_STOCK_CLERK` |

**Responses:**
- `201` → `AuthResponse { username, tenantId, roles[], permissions[], tokenType:"Bearer", accessToken }` — a JWT is issued immediately
- `400` invalid body / unknown tenant / wrong invite key / `ROLE_TENANT_ADMIN` self-assignment / unknown role
- `409` username already exists in tenant

### `POST /api/v1/auth/login/mock` — HS256 token
**Body (`LoginRequest`):** `username`, `tenantId`, `password` (all required, JSON body — credentials are never accepted in the URL).

- `200` → `AuthResponse` with HS256 JWT (claims: `sub`, `tenant_id`, `roles[]`, `permissions[]`)
- `400` missing/malformed body or fields · `401` invalid credentials

### `POST /api/v1/auth/login/asymmetric` — RS256 token
Same body/contract as `/login/mock`, returns an RS256 JWT signed by the service keypair.

### `GET /api/v1/auth/certs`
Returns the public JWK Set wrapped in `ApiResponse` (informational).

### `GET /api/v1/auth/certs/raw`
Returns the **raw** JWKS document `{"keys":[...]}` — this is the URI configured in every
service's `spring.security.oauth2.resourceserver.jwt.jwk-set-uri`.

---

## 5. Product Service — `product-service` (:8083)

Base `/api/products`. All endpoints require JWT + product permission.

### `POST /api/products` — `product:write`
**Body (`ProductRequest`):** `skuCode` (req), `name` (req), `price` (req, ≥0, Long — minor units). No other fields.
- `201` → `ProductResponse { id, tenantId, skuCode, name, price, description }`
- `400` validation · `409` duplicate SKU in tenant

### `GET /api/products` — `product:read`
- `200` → list of `ProductResponse` (tenant-scoped)

### `GET /api/products/{id}` — `product:read`
- `200` → `ProductResponse` · `404` not found / other tenant's product

---

## 6. Customer Service — `customer-service` (:8082)

Base `/api/customers`. JPA-backed (`t_customers`, UUID string IDs).

### `POST /api/customers` — `customer:write`
**Body (`CustomerRequest`):** `fullName` (req), `email` (req, valid format), `phone` (opt).
- `201` → `CustomerResponse { id, tenantId, fullName, email, phone, createdAt }`
- `400` validation · `409` duplicate email in tenant

### `GET /api/customers` — `customer:read` → `200` list of `CustomerResponse`

### `GET /api/customers/{id}` — `customer:read` → `200` / `404`

### `PUT /api/customers/{id}` — `customer:write`
Same body as create; replaces profile.
- `200` → updated `CustomerResponse` · `400` / `404` / `409` (email taken by another customer)

---

## 7. Inventory Service — `inventory-service` (:8086)

Base `/api/v1/erp/inventory`. JPA-backed; records `createdBy`/`updatedBy` from JWT subject.

### `POST /api/v1/erp/inventory` — `inventory:write`
**Body (`InventoryRequest`):** `skuCode` (req), `quantity` (req, ≥0).
- `201` → `InventoryResponse { id, tenantId, skuCode, quantity, createdBy, createdOn, updatedBy, updatedOn }`
- `400` · `409` SKU already exists in tenant

### `POST /api/v1/erp/inventory/deduct/{skuCode}/{quantity}` — `inventory:write`
Atomic inventory deduction. `quantity` path var ≥1.
- `200` → updated `InventoryResponse`
- `404` SKU unknown in tenant · `409` insufficient stock

### `POST /api/v1/erp/inventory/restore/{skuCode}/{quantity}` — `inventory:write`
Adds stock back (saga compensation).
- `200` → updated `InventoryResponse` · `404` unknown SKU

### `GET /api/v1/erp/inventory/check?skuCode=&quantity=` — `inventory:read`
- `200` → `result: true|false` — checks **available** stock (`quantity - heldQuantity`)
- `400` missing/invalid params

### `GET /api/v1/erp/inventory` — `inventory:read` → `200` list of `InventoryResponse` (now includes `heldQuantity`)

### `POST /api/v1/erp/inventory/adjust` — `inventory:write`
Absolute stock set (same body as create).
- `200` → updated `InventoryResponse` · `404` SKU unknown · `400` validation

### Stock holds (temporary reservation, BookMyShow-style) — `inventory:write` / `inventory:read`
`Inventory` carries `heldQuantity` + `@Version` (optimistic lock). Holds live in `t_inventory_holds` (`HELD → CONFIRMED | RELEASED | EXPIRED`); a scheduler sweeps expired holds every 30s and returns inventory to available.

- `POST /hold/{skuCode}/{quantity}?ttlSeconds=` (default 300) → `201 InventoryHoldResponse { id, tenantId, skuCode, quantity, status, expiresAt, createdAt }`; `409` insufficient *available* inventory or concurrent-update retries exhausted
- `POST /hold/{id}/confirm` → `200` hold `CONFIRMED`, inventory deducted, held released; `404` unknown · `409` already closed/expired
- `POST /hold/{id}/release` → `200` hold `RELEASED`, held quantity freed (inventory unchanged); same errors
- `GET /holds` — `inventory:read` → `200` list of all holds in tenant

---

## 8. Order Service — `order-service` (:8084)

Base `/api/orders`. Orchestrates the saga in §2.5 via Feign clients to
inventory/payment/shipping/notification (JWT relayed + internal service token).

### `POST /api/orders` — `order:write`
**Body (`OrderRequest`):**

| Field | Validation |
|---|---|
| `productId` | required |
| `skuCode` | required |
| `quantity` | required, > 0 |
| `paymentMethod` | optional (e.g. `CARD`) |
| `destinationAddress` | optional — forwarded to shipment |
| `customerEmail` | optional, must be valid email — forwarded to notification |
| `idempotencyKey` | optional — client-supplied dedup key; repeat requests return the existing order (DB-unique per tenant) |

**Flow:** fetch product (price lookup) → deduct inventory → process payment →
save order → create shipment → send notification.

**Responses:**
- `201` → `OrderResponse { id, tenantId, orderNumber, skuCode, quantity, totalPrice, status:"CONFIRMED", message }`
- `202` → `status:"DELAYED"` — only when the inventory call itself is unavailable (circuit open); business errors never produce this
- `400` validation · `404` product/SKU unknown in tenant · `409` insufficient stock · `500` unexpected downstream failure (after compensation)

### `GET /api/orders` — `order:read` → `200` list of `OrderResponse` (tenant-scoped)

### `GET /api/orders/{id}` — `order:read` → `200` `OrderResponse` · `404` (also for other tenants' IDs)

### `GET /api/orders/reports/sales.pdf` — `order:read`
Generates a PDF sales report for the caller's tenant (all orders: order number,
SKU, quantity, total, discount %, grand total) using OpenPDF.
- `200` `application/pdf` attachment · `401`/`403` without `order:read`

### Async report jobs — `/api/orders/reports/jobs` (request → poll → download pattern)
For heavy/large reports the synchronous endpoint above is bypassed: a job is
submitted, a scheduler builds the artifact in the background, the client polls
status, then downloads the file. Same pattern as the legacy `packageDownload*`
flow — adapted: artifact bytes live in `t_report_jobs.file_data` (no S3), and
"presigned URL" is replaced by an authenticated download endpoint.

| Endpoint | Permission | Behavior |
|---|---|---|
| `POST /api/orders/reports/jobs` | `order:read` | Body `{"reportType":"SALES_PDF"}`. `202` → `ReportJobResponse` (`status:SUBMITTED`, `jobToken` UUID). `400` bad type |
| `GET /api/orders/reports/jobs/{jobToken}/status` | `order:read` | `200` → status `SUBMITTED → PROCESSING → COMPLETED | FAILED` (+`errorMessage`, `downloadCount`). `404` unknown token (cross-tenant tokens also 404) |
| `GET /api/orders/reports/jobs?page=&size=` | `order:read` | `200` paginated history, newest first (max size 100) |
| `GET /api/orders/reports/jobs/{jobToken}/download` | `order:read` | `200` `application/pdf` attachment when `COMPLETED`; increments `downloadCount`. `404` unknown · `409` not COMPLETED |

Processing: `ReportJobSchedulerConfig` polls every 15s via `SimpleTaskScheduler`;
`ReportJobWorker` runs each job in phased `REQUIRES_NEW` transactions
(claim → generate → complete/fail) with the job's tenant bound — the same
tenant-safe pattern as inventory-hold expiry.

### Return / refund approval workflow — `/api/orders/returns`
A small state machine (`PENDING → APPROVED | REJECTED`) implementing a
manager-approval workflow without an external BPM engine:

| Endpoint | Permission | Behavior |
|---|---|---|
| `POST /api/orders/returns` | `order:write` | Body `{orderNumber, reason?}`. `201` → `ReturnResponse` (`status:PENDING`). `404` unknown order · `409` pending return already exists for that order |
| `GET /api/orders/returns` | `order:read` | `200` list of `ReturnResponse` |
| `POST /api/orders/returns/{id}/approve` | **`payment:write`** | Refunds payment via payment-service + restores inventory. `200` → `APPROVED` with `decidedBy/decidedAt`. `404` · `409` not pending / payment not refundable |
| `POST /api/orders/returns/{id}/reject` | `order:write` | `200` → `REJECTED`. `404` · `409` already decided |

Approval deliberately requires `payment:write` (cashier/owner), so ordinary
workers can request returns but cannot trigger refunds.

---

Base `/api/pricing/rules` (order-service). Tenant-scoped discount rules consumed
by `placeOrder` — see §2.5.

### `POST /api/pricing/rules` — `order:write`
**Body (`DiscountRuleRequest`):** `name` (req), `skuCode` (opt — blank = all SKUs),
`minQuantity` (req, ≥1), `discountPercent` (req, 0.01–100), `active` (opt, default true).
- `201` → `DiscountRuleResponse` · `400` validation

### `GET /api/pricing/rules` — `order:read` → `200` list of `DiscountRuleResponse`

### `DELETE /api/pricing/rules/{id}` — `order:write`
Soft-deletes (sets `active=false`). `200` → updated rule · `404`

---

## 9. Payment Service — `payment-service` (:8085)

Base `/api/payments`. JPA-backed (`t_payments`); `id` is a UUID string,
`orderNumber` links to orders.

### `POST /api/payments/process` — `payment:write`
**Body (`PaymentRequest`):** `orderNumber` (req), `amount` (req, >0), `method` (opt).
- `201` → `PaymentResponse { id, tenantId, orderNumber, amount, method, status:"COMPLETED", processedAt }`
- `400` validation — a second payment for the same `orderNumber` in the tenant → `409`

### `POST /api/payments/{orderNumber}/refund` — `payment:write`
- `200` → `PaymentResponse` with `status:"REFUNDED"`
- `404` no payment for that order number · `409` payment not in `COMPLETED` state (already refunded/failed)

### `GET /api/payments` — `payment:read` → `200` list
### `GET /api/payments/{id}` — `payment:read` → `200` / `404`

`Payment.Status` enum: `COMPLETED`, `FAILED`, `REFUNDED`.

---

## 10. Shipping Service — `shipping-service` (:8087)

Base `/api/shipping`. JPA-backed (`t_shipments`).

### `POST /api/shipping` — `shipment:write`
**Body (`ShipmentRequest`):** `orderNumber` (req), `destinationAddress` (req).
- `201` → `ShipmentResponse { id, tenantId, orderNumber, destinationAddress, status:"CREATED", updatedAt }`
- `400` validation · `409` duplicate shipment for order number in tenant

### `GET /api/shipping` — `shipment:read` → `200` list
### `GET /api/shipping/{id}` — `shipment:read` → `200` / `404`

### `PATCH /api/shipping/{id}/status?status=` — `shipment:write`
Query param `status` ∈ `CREATED | IN_TRANSIT | DELIVERED | CANCELLED`.
- `200` → updated `ShipmentResponse` · `400` invalid/missing status · `404`

---

## 11. Notification Service — `notification-service` (:8088)

Base `/api/notifications`. JPA-backed (`t_notifications`); "send" records
the dispatch (no external channel integration yet).

### `POST /api/notifications` — `notification:write`
**Body (`NotificationRequest`):** `recipient` (req), `message` (req),
`channel` (opt) ∈ `EMAIL | SMS | PUSH`.
- `201` → `NotificationResponse { id, tenantId, recipient, message, channel, sentAt }`
- `400` validation

### `GET /api/notifications` — `notification:read` → `200` list

---

## 12. API Gateway — `api-gateway` (:8080)

Edge layer. Reactive Spring Security validates the JWT (same HS256/RS256
hybrid decoder + `tenant_id`/`roles`/`permissions` claim requirements) **before**
routing; `/api/v1/auth/**` and actuator paths stay public. Discovery locator is
disabled — only explicit routes exist.

| Route | Backend | Extra |
|---|---|---|
| `/api/orders/**` | order-service | rate limit 1 req/s, burst 1, keyed by user — also serves `/api/orders/returns` and `/api/orders/reports` |
| `/api/pricing/**` | order-service | discount-rule management |
| `/api/products/**` | product-service | — |
| `/api/v1/erp/inventory/**` | inventory-service | rate limit 1 req/s, burst 1 |
| `/api/customers/**` | customer-service | — |
| `/api/payments/**` | payment-service | — |
| `/api/v1/auth/**` | auth-service | public |
| `/api/shipping/**` | shipping-service | — |
| `/api/notifications/**` | notification-service | — |

Rate limiting uses Redis (`spring.data.redis`, env `REDIS_HOST/PORT/PASSWORD`).
Exceeded → `429`. All downstream calls preserve the `Authorization` header, so
each service re-validates the JWT and rebuilds tenant context independently.

---

## 13. Configuration & Environment

Key env vars (see `.env.example` / `docker-compose.yml`):

| Variable | Purpose | Default (dev) |
|---|---|---|
| `JWT_SECRET_KEY` | HS256 signing/validation secret | long dev string in `application.yml` |
| `JWT_ISSUER_URI`, `JWT_JWK_SET_URI` | Token issuer + JWKS endpoint | `http://localhost:8081/api/v1/auth/certs/raw` |
| `INTERNAL_SERVICE_TOKEN` | Shared secret for `X-Internal-Service-Token` service-to-service auth | `change-me-internal-service-token` |
| `TENANT_INVITE_KEY_<TENANT>` / `APP_TENANTS_INVITEKEYS_<TENANT>` | Per-tenant registration invite keys | `demo` → `demo-invite-key-change-me` (compose only) |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | Per-service Postgres datasource | `jdbc:postgresql://localhost:5432/<svc>_db`, `postgres`/`admin1234` |
| `EUREKA_SERVER_URL` | Discovery endpoint | `http://localhost:8761/eureka/` |
| `REDIS_HOST/PORT/PASSWORD` | Gateway rate limiter | `localhost:6379` |

JPA uses `spring.jpa.hibernate.ddl-auto=update` — tables are created/updated
automatically on boot. `auth_db` is additionally seeded by `schema.sql`
(roles, permissions, role-permission grants) which re-runs on every startup.

---

## 14. Operational Notes

- **Build:** `mvn17.cmd clean install` (repo root; sets JDK 17). Services can run
  via `mvn17.cmd spring-boot:run -pl <module>` or the packaged jars.
- **Full stack:** `docker compose up` starts Postgres/Mongo/Redis/Kafka/Eureka;
  services still run on the host or as compose services.
- **Known limitations:** Kafka configured but unused; `config-server` optional;
  notifications are recorded, not delivered to real SMS/push providers; gateway
  rate limits cover only `/api/orders` and inventory routes; no automated test
  suite in the repo.
