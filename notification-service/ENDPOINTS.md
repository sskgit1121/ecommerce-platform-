# notification-service — Endpoint Reference

**Port:** 8088 · **Base:** `/api/notifications` · **Store:** PostgreSQL `notification_db`

## Purpose

Outbound notification records (email/SMS/push). Currently a persistence +
dispatch log — the order saga calls it after fulfillment; actual provider
delivery (SMTP/SMS gateway) is a future integration point.

## Security model

- reads → `notification:read`; writes → `notification:write`
- `internal:service` allowed (order-service notifies on order placement and
  return decisions via `LocalEventBus` → Feign)

## Endpoints

### `POST /api/notifications` — `notification:write`
**Aim:** record/dispatch a notification to a recipient.
**Enforces:** `@Valid` — `recipient` and `message` required; `channel` optional
(enum `EMAIL | SMS | PUSH`, defaults sensibly when absent).
**Body:** `NotificationRequest { recipient, message, channel? }`
**Response:** `201` → `NotificationResponse { id, tenantId, recipient, message, channel, sentAt }` · `400`

### `GET /api/notifications` — `notification:read`
**Aim:** list all notifications for the tenant.
**Response:** `200` → `NotificationResponse[]`
