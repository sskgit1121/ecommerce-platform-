# auth-service — Endpoint Reference

**Port:** 8081 · **Base:** `/api/v1/auth` · **Store:** PostgreSQL `auth_db`

## Purpose

Issues JWTs (HS256 symmetric + RS256 asymmetric), registers tenant users behind
an invite key, and exposes public keys so other services/gateway can validate
tokens. This is the identity root of the platform — every other service trusts
its tokens.

## Security model

- `register` is **public** but gated by a per-tenant `inviteKey`
  (`TENANT_INVITE_KEY_<TENANT>` env). Self-assigning `ROLE_TENANT_ADMIN` is
  rejected (400) — owner role is seeded, not self-granted.
- `login/*` endpoints are public; they verify BCrypt password + tenant, then
  embed `tenant_id`, roles, and permissions into the JWT.
- `certs` endpoints are public (they publish public keys only).

## Endpoints

### `POST /api/v1/auth/register` — public (invite-key gated)
**Aim:** create a tenant user account.
**Enforces:** `@Valid` — username (email, required), tenantId, password (≥6),
inviteKey, optional `role` (`ROLE_USER`/`ROLE_CASHIER`/`ROLE_STOCK_CLERK`;
admin self-assign → 400). Duplicate email+tenant → 409. Unknown/wrong invite
key → 403/400.
**Body:** `RegisterRequest { username, tenantId, password, inviteKey, role? }`
**Responses:** `201` → `AuthResponse { username, tenantId, roles[], permissions[], tokenType, accessToken }` · `400` validation · `403` bad invite key · `409` user exists

### `POST /api/v1/auth/login/mock` — public
**Aim:** dev/symmetric login — issues an HS256 JWT.
**Enforces:** `@Valid @RequestBody` — credentials travel in the JSON **body**,
never the URL (query-string passwords leak into logs/history). BCrypt password
check; tenant must match the user's tenant.
**Body:** `LoginRequest { username, tenantId, password }`
**Responses:** `200` → `AuthResponse` (with `accessToken`) · `400` missing/malformed body or fields · `401` bad credentials

### `POST /api/v1/auth/login/asymmetric` — public
**Aim:** production-style login — issues an RS256 JWT signed by the service key.
**Enforces:** same as `/login/mock`.
**Body:** `LoginRequest { username, tenantId, password }`
**Responses:** `200` → `AuthResponse` · `400` · `401`

### `GET /api/v1/auth/certs` — public
**Aim:** return the RSA public key/cert metadata as JSON for token validation.
**Responses:** `200` → `{ kty, kid, ... }` map

### `GET /api/v1/auth/certs/raw` — public
**Aim:** raw JWKS endpoint — identical payload, unwrapped (no `ApiResponse`
envelope) so standard JWT libraries can consume it directly.
**Responses:** `200` → JWKS JSON
