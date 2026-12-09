# customer-service — Endpoint Reference

**Port:** 8082 · **Base:** `/api/customers` · **Store:** PostgreSQL `customer_db`

## Purpose

Tenant-scoped customer directory (name/email/phone). JPA entity with
`tenant_id` filter — a tenant can never read or write another tenant's rows.

## Security model

Every endpoint requires a valid JWT and `@PreAuthorize`:
- reads → `customer:read` (all roles have it)
- writes → `customer:write` (owner/cashier; **stock clerk cannot**)
- `internal:service` authority also allowed (service-to-service calls)

## Endpoints

### `POST /api/customers` — `customer:write`
**Aim:** register a customer profile for the tenant.
**Enforces:** `@Valid` — `fullName` (required), `email` (required, valid
format), `phone` (optional). Duplicate email within tenant → 409. Tenant is
taken from the JWT, never from the client.
**Body:** `CustomerRequest { fullName, email, phone? }`
**Response:** `201` → `CustomerResponse { id, tenantId, fullName, email, phone, createdAt }` · `400` · `401` · `403` · `409`

### `GET /api/customers/{id}` — `customer:read`
**Aim:** fetch one customer.
**Enforces:** tenant filter — another tenant's ID returns **404** (not 403,
so existence isn't leaked).
**Response:** `200` → `CustomerResponse` · `404`

### `GET /api/customers` — `customer:read`
**Aim:** list all customers of the caller's tenant.
**Response:** `200` → `CustomerResponse[]` (tenant-scoped)

### `PUT /api/customers/{id}` — `customer:write`
**Aim:** update an existing customer's fields.
**Enforces:** same validation as create; 404 for unknown/other-tenant ID.
**Body:** `CustomerRequest` (full replace semantics)
**Response:** `200` → updated `CustomerResponse` · `400` · `404`
