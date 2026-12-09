# payment-service — Endpoint Reference

**Port:** 8085 · **Base:** `/api/payments` · **Store:** PostgreSQL `payment_db`

## Purpose

Payment records per order. Saga participant: order-service calls `process`
during checkout and `refund` during return approval. **Duplicate-payment
guard:** a second `process` for the same `orderNumber`+tenant → 409.

## Security model

- writes → `payment:write` (owner/cashier — money movement is deliberately
  NOT granted to stock clerks); reads → `payment:read`
- `internal:service` allowed (order-service + return workflow call these)

## Endpoints

### `POST /api/payments/process` — `payment:write`
**Aim:** charge a payment against an order number.
**Enforces:** `@Valid` — `orderNumber` required; `amount` required, >0;
`method` optional. **Duplicate guard:** existing payment for same
orderNumber+tenant → 409 (prevents double-charge on saga retries).
**Body:** `PaymentRequest { orderNumber, amount, method? }`
**Response:** `201` → `PaymentResponse { id, tenantId, orderNumber, amount, method, status, processedAt }` (`status: COMPLETED`) · `400` · `409` duplicate

### `POST /api/payments/{orderNumber}/refund` — `payment:write`
**Aim:** refund the payment for an order (return approval / saga compensation).
**Enforces:** payment must exist → 404; must be `COMPLETED` → 409 if already
`REFUNDED`/`FAILED`.
**Response:** `200` → `PaymentResponse` (`status: REFUNDED`) · `404` · `409`

### `GET /api/payments/{id}` — `payment:read`
**Aim:** fetch one payment. Cross-tenant ID → 404.
**Response:** `200` → `PaymentResponse` · `404`

### `GET /api/payments` — `payment:read`
**Aim:** list all payments for the tenant.
**Response:** `200` → `PaymentResponse[]`

**Status enum:** `COMPLETED | FAILED | REFUNDED`
