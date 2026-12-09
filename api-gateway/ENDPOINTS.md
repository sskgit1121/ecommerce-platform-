# api-gateway — Endpoint Reference

**Port:** 8080 · **Base:** route prefixes only (no own business API) · **Store:** none (Redis for rate limiting)

## Purpose

Single entry point. Edge JWT validation → tenant claim extraction → route to
the owning service via Eureka discovery. Edge auth means downstream services
never see unauthenticated traffic; `internal:service` tokens are injected for
service-to-service trust.

## Security model

- **Edge security:** JWT validated at the gateway; missing/invalid token → 401
  before routing. Public routes: `/api/v1/auth/**`, `/actuator/health`, JWKS.
- **Rate limiting:** Redis-backed `RequestRateLimiter` on
  `/api/orders/**` and `/api/v1/erp/inventory/**` → 429 when exceeded.
- **Locator disabled:** routes resolve via Eureka, not client-side load balancer.

## Routes (prefix → service)

| Route | Service | Rate-limited | Auth |
|---|---|---|---|
| `/api/v1/auth/**` | auth-service :8081 | no | public |
| `/api/customers/**` | customer-service :8082 | no | JWT |
| `/api/products/**` | product-service :8083 | no | JWT |
| `/api/orders/**` (incl. `/pricing`, `/returns`, `/reports`) | order-service :8084 | **yes** | JWT |
| `/api/payments/**` | payment-service :8085 | no | JWT |
| `/api/v1/erp/inventory/**` | inventory-service :8086 | **yes** | JWT |
| `/api/shipping/**` | shipping-service :8087 | no | JWT |
| `/api/notifications/**` | notification-service :8088 | no | JWT |

## Operational endpoints

### `GET /actuator/health` — public
**Aim:** gateway health. Note: reports DOWN with local Redis 5.0 due to an
old `INFO` format quirk — cosmetic only; routing works.
**Response:** `200`/`503` actuator JSON

### `GET /actuator/gateway/routes` — public (actuator)
**Aim:** list all registered gateway routes for debugging.
