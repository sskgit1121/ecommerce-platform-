# product-service — Endpoint Reference

**Port:** 8083 · **Base:** `/api/products` · **Store:** MongoDB (document catalog)

## Purpose

Product catalog — the only Mongo-backed service (documents fit catalog reads
better than relational rows). Tenant isolation via `MongoTenantInterceptor`
injecting `tenant_id` into every query.

## Security model

- reads → `product:read` (all roles)
- writes → `product:write` (owner + **stock clerk** — catalog is their domain;
  cashiers cannot)
- `internal:service` allowed for Feign callers (order-service price lookup)

## Endpoints

### `POST /api/products` — `product:write`
**Aim:** add a product to the tenant catalog.
**Enforces:** `@Valid` — `skuCode` (required), `name` (required), `price`
(required, ≥0, Long minor units). Duplicate SKU in tenant → 409.
**Body:** `ProductRequest { skuCode, name, price, description? }`
**Response:** `201` → `ProductResponse { id, tenantId, skuCode, name, price, description }` · `400` · `409`

### `GET /api/products/{id}` — `product:read`
**Aim:** fetch one product (used by order-service for price lookup).
**Enforces:** tenant-scoped — cross-tenant ID → 404.
**Response:** `200` → `ProductResponse` · `404`

### `GET /api/products` — `product:read`
**Aim:** list the tenant's catalog.
**Response:** `200` → `ProductResponse[]`
