# Telegram Bot Studio — Remote Webhook Server

This is a separate Node.js 22 service for remote Telegram bot execution. It does not run inside the Android APK.

## Required environment
- `PUBLIC_BASE_URL`: public HTTPS origin of this service.
- `DATABASE_URL`: PostgreSQL connection string.
- `ADMIN_API_KEY`: long random bearer credential used by the app/backend operator.
- `MASTER_ENCRYPTION_KEY`: base64-encoded 32-byte key. Generate using `openssl rand -base64 32`.
- `PORT`: optional, defaults to 8080.

Never commit real credentials. Use the hosting provider's secret/environment-variable manager.

## Run locally
1. Create a PostgreSQL database.
2. Copy `.env.example` to `.env` and fill in secrets.
3. Run `npm install`.
4. Run `npm test`.
5. Run `npm start`.

The service creates its required table on startup. Put it behind a trusted HTTPS endpoint before registering Telegram webhooks.

## API
All management endpoints require `Authorization: Bearer ADMIN_API_KEY`.

- `GET /health` — health check.
- `POST /api/bots` JSON `{ "token": "..." }` — validates the token with Telegram, encrypts it at rest, and registers a secret-protected webhook. Returns the generated bot ID and webhook URL.
- `GET /api/bots` — list registered bots and saved flow definitions (never returns tokens or webhook secrets).
- `PUT /api/bots/:id/flow` — save ordered reply steps. A reply can have a `conditions` array; all conditions must match (AND). Supported operators are `contains`, `equals` and `startsWith`. A reply with `branch: "else"` runs only when the previous conditional reply did not match. Replies without conditions are defaults, and every matching reply is sent. Example:
  ```json
  {
    "flow": [
      { "type": "reply", "conditions": [{ "operator": "contains", "value": "hello" }], "text": "Hi {message}" },
      { "type": "reply", "branch": "else", "text": "I did not find a greeting." },
      { "type": "reply", "text": "This default reply is always sent too." }
    ]
  }
  ```
- `DELETE /api/bots/:id` — remove the bot and request Telegram webhook removal.

Telegram sends updates to `POST /webhooks/telegram/:id`; the service validates Telegram's `X-Telegram-Bot-Api-Secret-Token` header before processing. Each `(bot_id, update_id)` is protected by a PostgreSQL unique constraint. Active or processed duplicates are acknowledged without a second execution. If a process crashes before marking an update processed, the pending claim becomes eligible for retry after a 10-minute lease. A failed Telegram `sendMessage` releases its claim immediately. Telegram API requests have a 30-second timeout, shorter than the claim lease.

## Current limitations
This is the first remote-runtime foundation, not the finished cloud product. The management API currently uses one operator API key, flow execution supports text replies, AND condition groups, Else branches and multiple matching replies, and the Android app requires a deployed server plus configured HTTPS URL and credentials before remote execution is available. The lease recovery is at-least-once protection, not a guarantee of exactly-once delivery: if Telegram accepts a reply and the server crashes before recording completion, a later retry can send the reply again. Deploy with HTTPS, PostgreSQL backups, rate limiting, monitoring and a restricted admin credential before production use.
