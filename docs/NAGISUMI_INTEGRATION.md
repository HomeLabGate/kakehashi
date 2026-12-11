# Nagisumi integration protocol v1

Kakehashi is a standalone companion app. Nagisumi (or any approved caller)
talks to it over a versioned, pairing-gated IPC contract. Provider API keys
never leave Kakehashi, and no capability exposes workspace or web tools.

See `docs/PLAN.md` for the phased plan and design direction. This document
is the wire spec; `KakehashiContract.kt` and `IntegrationPolicy.kt` are its
executable form on this side, mirrored in Nagisumi's `:core:contracts`.

## Transport

- Bound service, intent action `app.nagisumi.kakehashi.action.INTEGRATION`,
  package `app.nagisumi.kakehashi`.
- Android `Messenger`. Request message `what = 1`, response `what = 2`,
  cancel `what = 3`. The JSON payload is a string in the message Bundle
  under key `payload`. Replies go to the request's `replyTo` Messenger.
- Intents are only for opening Kakehashi and pairing
  (`app.nagisumi.kakehashi.action.PAIR`), never for model requests.

## Pairing

1. A caller binds and sends a `status` request. Kakehashi identifies the
   caller from the Binder calling UID: package name(s) plus signing
   certificate SHA-256. Unapproved callers receive `PAIRING_REQUIRED`.
2. The caller opens the pairing action. Kakehashi shows the requesting
   package, certificate fingerprint, and requested capabilities. The user
   approves or denies inside Kakehashi.
3. Approval is stored per package + certificate + capability set, listed in
   settings with last-used time, and revocable at any time. Every request
   re-checks package and certificate; revocation takes effect on the next
   request. Debug and release builds pair separately.
4. The pairing intent may carry requested capability wire names in the
   `app.nagisumi.kakehashi.extra.CAPABILITIES` StringArrayList extra. They are
   shown to the user and only what is shown can be granted; with no extra,
   only `status` is requested. Identity never comes from extras: the
   pairing screen trusts only `getCallingPackage()`, so callers must use
   `startActivityForResult`.

## Requests

```json
{
  "protocolVersion": 1,
  "requestId": "123e4567-e89b-12d3-a456-426614174000",
  "capability": "rewrite",
  "text": "text to rewrite",
  "style": "FIX",
  "instruction": "optional, CUSTOM style only"
}
```

- `capability`: `status`, `chat`, or `rewrite`. Nothing else exists in v1.
- `chat` uses `text` (max 32,000 chars) and optional `systemText`.
- `rewrite` uses `text` (max 8,000 chars), `style` one of `FIX`, `SHORTER`,
  `FORMAL`, `FRIENDLY`, `LIST`, `CUSTOM`, and `instruction` for `CUSTOM`.
- One in-flight request per caller in v1. Cancel sends `what = 3` with the
  `requestId` to cancel.

## Responses

```json
{
  "protocolVersion": 1,
  "requestId": "123e4567-e89b-12d3-a456-426614174000",
  "ok": true,
  "text": "result text",
  "providerId": "openai",
  "model": "model actually used"
}
```

`status` responses carry `paired`, `capabilities` (granted wire names), and
`providerConfigured` instead of `text`. They never carry provider names,
base URLs, or keys.

Errors set `ok: false` and a typed `error` code: `PAIRING_REQUIRED`,
`CAPABILITY_DENIED`, `UNSUPPORTED_PROTOCOL`, `INVALID_REQUEST`,
`TOO_LARGE`, `RATE_LIMITED`, `NO_PROVIDER`, `PROVIDER_ERROR`, `TIMEOUT`,
`CANCELLED`, `NOT_IMPLEMENTED`. Raw provider error bodies are not forwarded.

## Rules

- Unknown protocol versions are rejected, never guessed.
- Oversize or blank input is rejected before any provider call.
- Per-caller rate limiting applies in addition to per-provider limits.
- IPC transcripts are not persisted by default. Logs hold metadata only
  (caller, capability, provider, latency, outcome), never content.
- Chat and rewrite run with tools disabled. Tool use remains an in-app,
  user-visible activity.

## Phase 1a implementation status

The integration service, approved-caller store, pairing screen, and
settings revoke list are implemented. Only `status` returns data; granted
`chat` and `rewrite` requests pass pairing and policy checks and then
return `NOT_IMPLEMENTED` until Phase 2 wires them to the gateway router
with tools disabled.
