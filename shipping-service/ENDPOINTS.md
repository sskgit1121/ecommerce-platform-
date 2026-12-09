# shipping-service — Endpoint Reference

**Port:** 8087 · **Base:** `/api/shipping` · **Store:** PostgreSQL `shipping_db`

## Purpose

Shipment records created during the order saga's fulfill step; status tracks
the delivery lifecycle.

## Security model

- reads → `shipment:read`; writes → `shipment:write` (owner/worker roles)
- `internal:service` allowed (order-service creates shipments)

## Endpoints

### `POST /api/shipping` — `shipment:write`
**Aim:** create a shipment for an order.
**Enforces:** `@Valid` — `orderNumber` and `destinationAddress` required.
Initial status `CREATED`.
**Body:** `ShipmentRequest { orderNumber, destinationAddress }`
**Response:** `201` → `ShipmentResponse { id, tenantId, orderNumber, destinationAddress, status, updatedAt }` · `400`

### `GET /api/shipping/{id}` — `shipment:read`
**Aim:** fetch one shipment. Cross-tenant ID → 404.
**Response:** `200` → `ShipmentResponse` · `404`

### `GET /api/shipping` — `shipment:read`
**Aim:** list all shipments for the tenant.
**Response:** `200` → `ShipmentResponse[]`

### `PATCH /api/shipping/{id}/status?status=` — `shipment:write`
**Aim:** advance the shipment lifecycle.
**Enforces:** `status` must be a valid enum value → 400 otherwise; unknown ID → 404.
**Response:** `200` → updated `ShipmentResponse` · `400` · `404`

**Status enum:** `CREATED | IN_TRANSIT | DELIVERED | CANCELLED`
