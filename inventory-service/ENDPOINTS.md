# inventory-service — Endpoint Reference

**Port:** 8086 · **Base:** `/api/v1/erp/inventory` · **Store:** PostgreSQL `inventory_db`

## Purpose

Stock levels per SKU with **optimistic locking** (`@Version`) and temporary
**inventory holds** (BookMyShow-style seat reservation): reserve stock for a
TTL, then confirm (deduct) or release; a scheduler auto-expires stale holds.

## Security model

- reads → `inventory:read`; writes → `inventory:write` (owner + stock clerk;
  cashier cannot)
- `internal:service` allowed (order-service saga calls deduct/restore)
- Cross-tenant SKU/hold IDs → 404

## Endpoints

### `POST /api/v1/erp/inventory` — `inventory:write`
**Aim:** create an inventory row for a SKU.
**Enforces:** `@Valid` — `skuCode` required; `quantity` ≥0. Duplicate SKU in
tenant → 409.
**Body:** `InventoryRequest { skuCode, quantity }`
**Response:** `201` → `InventoryResponse { id, tenantId, skuCode, quantity, heldQuantity, createdBy, createdOn, updatedBy, updatedOn }` · `400` · `409`

### `GET /api/v1/erp/inventory` — `inventory:read`
**Aim:** list all inventory rows for the tenant (includes `heldQuantity`).
**Response:** `200` → `InventoryResponse[]`

### `POST /api/v1/erp/inventory/deduct/{skuCode}/{quantity}` — `inventory:write`
**Aim:** atomically deduct stock (order saga step; `quantity` ≥1).
**Enforces:** tenant-scoped SKU lookup; resulting quantity can't go negative → 409.
**Response:** `200` → updated `InventoryResponse` · `404` unknown SKU · `409` insufficient inventory

### `POST /api/v1/erp/inventory/restore/{skuCode}/{quantity}` — `inventory:write`
**Aim:** add stock back (saga compensation / return approval).
**Response:** `200` → updated `InventoryResponse` · `404`

### `GET /api/v1/erp/inventory/check?skuCode=&quantity=` — `inventory:read`
**Aim:** availability check — `true` when `quantity - heldQuantity >= requested`.
**Enforces:** `quantity` ≥0.
**Response:** `200` → `result: true|false` · `400`

### `POST /api/v1/erp/inventory/adjust` — `inventory:write`
**Aim:** absolute stock set (same body as create; SKU must exist).
**Response:** `200` → updated `InventoryResponse` · `404` unknown SKU · `400`

## Inventory holds (temporary reservation)

`HELD → CONFIRMED | RELEASED | EXPIRED`. Optimistic `@Version` + 3-retry on
concurrent updates; `InventoryHoldExpiryService` sweeps expired holds every
30s and returns quantity to available.

### `POST /api/v1/erp/inventory/hold/{skuCode}/{quantity}?ttlSeconds=` — `inventory:write`
**Aim:** reserve `quantity` of a SKU for `ttlSeconds` (default 300).
**Enforces:** `quantity` ≥1; available (`quantity - heldQuantity`) must cover
it → 409; concurrent-update retries exhausted → 409.
**Response:** `201` → `InventoryHoldResponse { id, tenantId, skuCode, quantity, status, expiresAt, createdAt }` · `404` · `409`

### `POST /api/v1/erp/inventory/hold/{id}/confirm` — `inventory:write`
**Aim:** convert hold to a real deduction (purchase completed).
**Enforces:** hold must be `HELD` and unexpired → 409 otherwise.
**Response:** `200` → `InventoryHoldResponse` (`CONFIRMED`) · `404` · `409`

### `POST /api/v1/erp/inventory/hold/{id}/release` — `inventory:write`
**Aim:** cancel the hold, freeing reserved quantity (stock unchanged).
**Response:** `200` → `InventoryHoldResponse` (`RELEASED`) · `404` · `409`

### `GET /api/v1/erp/inventory/holds` — `inventory:read`
**Aim:** list all holds for the tenant (any status).
**Response:** `200` → `InventoryHoldResponse[]`
