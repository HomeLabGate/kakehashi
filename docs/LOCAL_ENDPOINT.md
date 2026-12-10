# Local OpenAI-compatible endpoint

Kakehashi can optionally serve a small OpenAI-compatible API on the phone
itself, so other on-phone apps use one endpoint and Kakehashi's routing
(combos, failover, health, usage) instead of holding provider keys:

- `POST http://127.0.0.1:8765/v1/chat/completions`
- `GET  http://127.0.0.1:8765/v1/models`

The port is configurable in Settings (1024–65535). The endpoint is **off by
default**, binds **127.0.0.1 only**, and lives only while the Kakehashi
process is open — there is no foreground service keeping it alive.

## Authentication and its limits

The Nagisumi pairing protocol (`docs/NAGISUMI_INTEGRATION.md`) identifies a
caller from the Binder calling UID: package name plus signing-certificate
SHA-256, checked by `IntegrationPolicy`. **That identity cannot be verified
over loopback HTTP.** A TCP connection to 127.0.0.1 carries no Android UID,
package or certificate, so this endpoint does not claim to know which app is
calling, and it is not a substitute for the pairing protocol.

Instead, enabling the endpoint in Settings generates a bearer token on the
device (32 random bytes, stored in the same Keystore-encrypted store as
provider keys, shown only in Settings). Every request must send it:

```http
Authorization: Bearer kh_...
```

The token is compared in constant time. Copy it into the paired app once;
regenerating it in Settings revokes the old token immediately, and switching
the endpoint off stops the server. Treat the token like an API key: **any
app on the phone that obtains it can use the endpoint** until it is
regenerated. There is no unauthenticated mode — the server refuses to start
without a token.

Other limits, mirroring the pairing rules:

- Provider API keys never leave Kakehashi; replies and errors contain no
  provider credentials or raw provider error bodies.
- No tools: requests carrying `tools`/`functions` are rejected.
- Only models already in the configured route are served (see below);
  arbitrary provider/model pairs cannot be requested.
- Non-streaming only (`stream: true` is rejected), 60 requests/minute,
  bounded body size and message count/length.

## Models

`GET /v1/models` returns `kakehashi/auto` plus one id per route target,
`<providerId>/<model>` (the model part may itself contain slashes). In a
chat request:

- `"model": "kakehashi/auto"` (or no model) uses the configured routing:
  strategy, combo, failover and health ordering as in the app.
- `"model": "<providerId>/<model>"` pins that single target (a combo of
  one). Ids not in the route return `404 model_not_found`.

Responses are standard `chat.completion` objects; `model` names the
provider/model that actually answered, and `usage` is included when the
provider reported token counts.

## Gateway behaviour behind the endpoint

- **Combos:** Settings → Route combo is an ordered list of (provider, model)
  targets, so one aggregator provider can fail over across its models.
  Single mode is a combo of one. An empty combo keeps the older behaviour:
  enabled providers in order, each with its configured model.
- **Error classification:** 400/422 (and other client errors) stop
  immediately — the same request would fail everywhere. 401/403/404
  (model not found), 408, 429, 5xx and timeouts fail over to the next
  target. A 429's `Retry-After` (seconds or HTTP-date) becomes that
  target's exact cooldown.
- **Health checks:** while the app is open, each enabled provider gets a
  light `GET /models` probe on start and every N minutes (Settings, default
  5, 0 = off; ChatGPT OAuth has no list endpoint and is skipped). Results
  feed the same health state the router orders by.
- **Usage:** requests, token counts from `usage`, and latency p50/p95 are
  tracked per provider/model and shown in Settings.
