# Kakehashi plan and Nagisumi integration design

Date: 2026-12-09
Repos: the private `kakehashi` and `Nagisumi-v2` repositories

## What Kakehashi is

Kakehashi (bridge) is a standalone native Android AI gateway and agent harness:
multi-provider chat (OpenAI- and Anthropic-compatible), ordered fallback and
round-robin routing, per-provider rate limits, an optional HTTP proxy, and
workspace/web tools scoped to a user-selected folder. It has no third-party
runtime dependencies, encrypts API keys with an Android Keystore key, and
already builds with Nagisumi's Gradle/AGP/Kotlin versions.

## Decision: companion app, not merged code

Kakehashi stays its own repo and APK. Nagisumi integrates with it as an
optional companion:

- Provider API keys never leave Kakehashi. Nagisumi never stores, syncs, or
  sees them, and they do not enter Nagisumi's shared-accounts provider.
- Nagisumi keeps working fully without Kakehashi installed, and Kakehashi
  keeps working without Nagisumi.
- The bridge is a versioned, pairing-gated IPC contract, not a shared
  library, submodule, or copied code. Each repo mirrors the contract
  constants and pins them with tests.
- Kakehashi is not added to Nagisumi's `SuiteApp` enum or release catalog
  yet: its application ID is `cloud.codex.gateway`, not
  `app.nagisumi.kakehashi`, and suite assumptions (`.debug` suffix, same
  signing key, catalog asset) do not hold. Promoting it is a later owner
  decision (see Open decisions).

## Integration architecture

```text
Nagisumi (launcher, voice IME, suite apps)
  :core:contracts        KakehashiContract: ids, actions, routes, limits
  :ai:kakehashi-client   (later) bound-service client, status, RewriteEngine
        |
        |  Binder Messenger, JSON payload, protocol v1
        |  caller package + signing-cert pairing, per-capability grants
        v
Kakehashi
  IntegrationService     exported, pairing-gated, capability policy
  GatewayRouter          existing provider routing, keys in Keystore
  AgentController/tools  in-app user only; never exposed over IPC by default
```

Why Messenger + JSON: no shared AIDL artifact to publish between repos, no
new dependencies on either side, async replies fit long model calls, and a
reply Messenger can later carry streaming events. Intents are used only for
opening Kakehashi and for the pairing flow, never for model requests.

### Pairing and caller authentication

An exported service that spends the user's API quota must not trust callers.

1. Nagisumi binds and sends `status`. Kakehashi checks the Binder calling
   UID's packages and signing-certificate SHA-256 against its approved
   caller store. Unknown callers get `PAIRING_REQUIRED` and nothing else.
2. Nagisumi opens Kakehashi's pairing screen. Kakehashi shows the requesting
   package, its certificate fingerprint, and the capabilities requested.
   The user approves or denies in Kakehashi; approval is stored per
   package + certificate + capability set.
3. Every later request re-checks package and certificate. Debug and release
   builds pair separately. Approvals are listed and revocable in Kakehashi
   settings, with last-used time.
4. This works whether or not both apps share a signing key. If they later
   do, a signature-level permission can be added as defence in depth, not
   as a replacement for pairing.

### Capabilities (protocol v1)

- `status`: installed/protocol version, paired state, granted capabilities,
  whether any provider is configured. No provider names or keys.
- `chat`: one user prompt (optional system text), no tools, no workspace or
  web access, result includes provider/model actually used.
- `rewrite`: text + style + optional instruction, mirroring Nagisumi's
  `RewriteStyle` names, so a `RewriteEngine` adapter is a thin mapping.

Explicitly not in v1: workspace/web tools for external callers, conversation
history access, provider configuration, key export. Tool use stays an
in-app, user-visible activity. Any future external tool capability needs a
per-session confirmation inside Kakehashi.

### Request rules

- Protocol version field on every message; unknown versions are rejected
  with `UNSUPPORTED_PROTOCOL`, never guessed.
- Caller-supplied request ID (UUID), one in-flight request per caller in v1,
  cancellation by request ID.
- Size limits: chat input 32,000 chars, rewrite input 8,000 chars; oversize
  is rejected before any provider call.
- Per-caller rate limit in addition to existing per-provider limits.
- Typed error codes: `PAIRING_REQUIRED`, `CAPABILITY_DENIED`,
  `UNSUPPORTED_PROTOCOL`, `INVALID_REQUEST`, `TOO_LARGE`, `RATE_LIMITED`,
  `NO_PROVIDER`, `PROVIDER_ERROR`, `TIMEOUT`, `CANCELLED`.
- IPC transcripts are not persisted by default and never logged with
  content. Metadata only: caller, capability, provider, latency, outcome.

### Privacy rules on the Nagisumi side

- On-device first: rule-based and on-device LLM rewrite remain the default.
  Kakehashi is an opt-in cloud path, off until the user enables it.
- The voice IME never sends sensitive-field text (password/PIN/OTP policy
  already exists) and labels the cloud chip as Kakehashi so sending text to
  a provider is never ambiguous.
- No silent fallback from on-device to cloud. If Kakehashi is absent,
  unpaired, or errors, Nagisumi says so and keeps the original text.

## Design direction

Kakehashi currently uses platform views with a light paper/teal theme.
Nagisumi is true-black glass with a near-white accent. Alignment plan,
without adding Compose or runtime dependencies to Kakehashi:

- Adopt Nagisumi's token values (true black, surface greys, radii, spacing,
  type scale) as plain constants in Kakehashi's `Ui` helpers; keep teal
  only as a semantic bridge/status colour, not a general accent.
- Glass is approximated with translucent fills and hairline borders on
  platform views; no blur dependency.
- Bridge motif for the icon: two banks and an arc, monochrome line on
  black, matching the Nagisumi icon-pack language. Final art is owner-gated
  like Nagisumi task 095.
- Pairing and capability screens are first-class design surfaces: who is
  asking, what they may do, what leaves the device, revoke in one tap.

## Phases

### Phase 0: contract and plan (first slice, draft PRs in both repos)

- Kakehashi: this plan as `docs/PLAN.md`, integration spec in
  `docs/NAGISUMI_INTEGRATION.md`, pure-Kotlin contract + caller-policy
  validation with unit tests. No exported service yet.
- Nagisumi: `docs/KAKEHASHI.md`, `KakehashiContract` in `:core:contracts`
  mirroring the same constants, contract tests pinning the shared values.
- Both PRs draft, owner merges. Kakehashi repo rules require that; Nagisumi
  CI is currently blocked (Actions runs failing instantly, task 104), so
  nothing merges without a passing run.

### Phase 1: service and pairing

- Kakehashi: `IntegrationService` (Messenger), approved-caller store,
  pairing activity, settings list with revoke, `status` capability.
- Nagisumi: `:ai:kakehashi-client` module, bind/status client, Settings
  surface showing not-installed / unpaired / paired states.
- Acceptance: unpaired caller can do nothing but learn pairing is required;
  revoked caller is rejected on the next request; unit tests for policy,
  owner device check for pairing.

### Phase 2: chat and rewrite

- Kakehashi: `chat` and `rewrite` capabilities through `GatewayRouter`
  with tools disabled, limits, cancellation, typed errors.
- Nagisumi: `RewriteEngine` adapter behind an opt-in toggle, cloud chip in
  the voice panel, launcher search "Ask Kakehashi" handoff.
- Acceptance: rewrite round-trips on device; sensitive fields never send;
  absent/unpaired/error states keep original text.

### Phase 3: suite handoffs

- Share/send-to Kakehashi from Notes, Files, Feed with an explicit preview
  of exactly what will be sent; `nagisumi://kakehashi/...` deep links
  handled by Kakehashi; return-result flow where it makes sense.

### Phase 4: design, release, hardening

- Token/theme alignment, icon, CI for Kakehashi (none exists yet), release
  signing decision, package-ID decision, catalog/suite promotion decision.
- Hardening backlog from the current code: streaming, request cancellation
  in the agent loop, provider preset freshness, cleartext warnings per
  provider, delete confirmation for workspace tools, conversation-store
  encryption at rest.

### Phase 5: later, only if wanted

- Streaming IPC events, per-capability routing profiles (cheap model for
  rewrite, strong model for chat), usage/cost reporting, MCP client support
  inside Kakehashi.

## Open decisions for the owner

1. Package ID: keep `cloud.codex.gateway` (preserves installed data) or
   rename to `app.nagisumi.kakehashi` before any release (cleaner suite
   story, breaks existing installs and pairings). Recommendation: keep for
   now, decide at Phase 4.
2. Signing: same key as Nagisumi suite or its own? Pairing works either
   way; same key enables signature-permission defence in depth and suite
   catalog promotion.
3. Cloud rewrite default: off/opt-in (recommended) vs on when paired.

## Verification limits right now

- No Java/Android SDK in this VM, so nothing is compiled locally here.
- Kakehashi has no CI workflow yet; Nagisumi Actions runs are failing
  instantly (apparent minutes/spending limit), blocking task 104's PR #57.
- Phase 0 code is pure Kotlin with JVM unit tests, written to be checked by
  CI once Actions runs again, and by a laptop build meanwhile.
  Nothing is claimed built or device-tested.
