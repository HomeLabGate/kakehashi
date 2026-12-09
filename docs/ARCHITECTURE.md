# Architecture

The app deliberately uses Android platform APIs and Kotlin only at runtime.

```text
MainActivity ── AgentController ── GatewayRouter ── HttpChatTransport
                     │                   │             ├─ OpenAiCodec
                     │                   │             └─ AnthropicCodec
                     │                   └─ RateLimiter
                     └─ AgentTools
                           ├─ WorkspaceTools (SAF / DocumentsContract)
                           └─ WebFetchTool (HttpURLConnection)

SettingsActivity ── ProviderStore ── SecretStore (Android Keystore AES/GCM)
       └─ ProviderEditActivity
```

- `data/`: provider models, presets, persistent routing settings, encrypted secrets.
- `net/`: provider-neutral message/tool models, wire codecs, HTTP transport, rate limiting and failover.
- `tools/`: constrained workspace and public web tools.
- `agent/`: single-threaded agent loop and atomic private conversation persistence.
- `ui/`: native Android activities and shared lightweight view helpers.

`GatewayMessage` is provider-neutral. OpenAI assistant `tool_calls` and `tool` messages map to Anthropic `tool_use` and `tool_result` content blocks. The Anthropic codec groups consecutive tool results into one user turn as required by the Messages API.

The router invokes enabled providers in order. Round-robin changes only the first provider; remaining providers still form a failover chain. Each provider has an independent fixed-window requests/minute limiter. Calls run on the agent's background executor and UI callbacks return through the main looper.

The Storage Access Framework provides user-granted, revocable tree access without broad storage permission. File operations resolve each path segment below the selected document tree. The app requests no `READ_EXTERNAL_STORAGE` or `MANAGE_EXTERNAL_STORAGE` permission.
