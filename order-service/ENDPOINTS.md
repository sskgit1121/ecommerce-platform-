# order-service — Endpoint Reference

**Port:** 8084 · **Base:** `/api/orders`, `/api/pricing/rules`, `/api/orders/returns`, `/api/orders/reports` · **Store:** PostgreSQL `order_db`

## Purpose

The business core: order placement saga (inventory → payment → persist →
fulfill with compensation), tenant-scoped discount rules, return/refund
approval workflow, and async PDF report jobs. Orchestrates the other services
via Feign + Resilience4j.

## Security model

- order write → `order:write`; reads → `order:read`
- discount-rule write → `order:write`; reads → `order:read`
- return **approve** → `payment:write` (only owner/cashier can trigger refunds)
- report jobs → `order:read`
- `internal:service` authority accepted on all endpoints

## `/api/orders`

### `POST /api/orders` — `order:write`
**Aim:** place an order — runs the saga: check stock → deduct inventory →
process payment → persist order → create shipment + notification.
**Enforces:** `@Valid` — `productId`, `skuCode` required; `quantity` > 0;
`customerEmail` valid if present; optional `idempotencyKey` (unique per
tenant — duplicate submit returns the existing order instead of double
charging). Best matching active `DiscountRule` applied to the total.
**Body:** `OrderRequest { productId, skuCode, quantity, paymentMethod?, destinationAddress?, customerEmail?, idempotencyKey? }`
**Responses:** `201` → `OrderResponse { id, tenantId, orderNumber, skuCode, quantity, totalPrice, discountPercent, status, message }` · `202` `status:"DELAYED"` when inventory is unreachable (circuit open) · `400` · `404` product/SKU unknown · `409` insufficient inventory / duplicate payment guard

### `GET /api/orders/{id}` — `order:read`
**Aim:** fetch one order. Cross-tenant ID → 404.
**Response:** `200` → `OrderResponse` · `404`

### `GET /api/orders` — `order:read`
**Aim:** list all orders for the tenant.
**Response:** `200` → `OrderResponse[]`

## `/api/pricing/rules` — discount rule engine

### `POST /api/pricing/rules` — `order:write`
**Aim:** create a tenant discount rule (evaluated on every order; highest
matching discount wins; cached in L1 `TtlLruCache` with invalidation).
**Enforces:** `@Valid` — `name` required; `minQuantity` ≥1; `discountPercent`
0.01–100; `skuCode` blank = applies to all SKUs; `active` defaults true.
**Body:** `DiscountRuleRequest { name, skuCode?, minQuantity, discountPercent, active? }`
**Response:** `201` → `DiscountRuleResponse` · `400`

### `GET /api/pricing/rules` — `order:read`
**Aim:** list the tenant's discount rules.
**Response:** `200` → `DiscountRuleResponse[]`

### `DELETE /api/pricing/rules/{id}` — `order:write`
**Aim:** deactivate a rule (soft delete — `active=false`, kept for audit).
**Response:** `200` → updated `DiscountRuleResponse` · `404`

## `/api/orders/returns` — return/refund workflow

State machine `PENDING → APPROVED | REJECTED`. Approve runs the compensation
saga in reverse: payment refund + inventory restore.

### `POST /api/orders/returns` — `order:write`
**Aim:** request a return for an order.
**Enforces:** `orderNumber` required; one PENDING return per order → 409.
**Body:** `ReturnRequest { orderNumber, reason? }`
**Response:** `201` → `ReturnResponse { id, tenantId, orderNumber, reason, status, requestedBy, decidedBy, decidedAt, createdAt }` · `404` order unknown · `409` duplicate pending

### `GET /api/orders/returns` — `order:read`
**Aim:** list return cases for the tenant.
**Response:** `200` → `ReturnResponse[]`

### `POST /api/orders/returns/{id}/approve` — **`payment:write`**
**Aim:** approve → refund payment + restore inventory.
**Enforces:** must be `PENDING` → 409 otherwise; payment must be refundable.
**Response:** `200` → `ReturnResponse` (`APPROVED`, `decidedBy/decidedAt` set) · `404` · `409`

### `POST /api/orders/returns/{id}/reject` — `order:write`
**Aim:** reject a pending return.
**Response:** `200` → `ReturnResponse` (`REJECTED`) · `404` · `409`

## `/api/orders/reports` — sales reports

### `GET /api/orders/reports/sales.pdf` — `order:read`
**Aim:** synchronous PDF sales report (all tenant orders + grand total, OpenPDF).
**Response:** `200` `application/pdf` attachment · `401`/`403`

### `POST /api/orders/reports/jobs` — `order:read`
**Aim:** submit an **async** report job (heavy reports shouldn't block the
request thread). Scheduler builds the PDF within ~15s.
**Body:** `ReportJobRequest { reportType: "SALES_PDF" }`
**Response:** `202` → `ReportJobResponse { jobToken, reportType, status:SUBMITTED, ... }` · `400` bad type

### `GET /api/orders/reports/jobs/{jobToken}/status` — `order:read`
**Aim:** poll job progress: `SUBMITTED → PROCESSING → COMPLETED | FAILED`.
**Response:** `200` → `ReportJobResponse` (+`errorMessage` on failure) · `404` unknown/cross-tenant token

### `GET /api/orders/reports/jobs?page=&size=` — `order:read`
**Aim:** paginated job history, newest first (size capped at 100).
**Response:** `200` → `Page<ReportJobResponse>`

### `GET /api/orders/reports/jobs/{jobToken}/download` — `order:read`
**Aim:** download the generated PDF; increments `downloadCount`.
**Response:** `200` `application/pdf` · `404` unknown · `409` job not COMPLETED
