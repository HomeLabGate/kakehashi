# Architecture

The app deliberately uses Android platform APIs and Kotlin only at runtime.

```text
MainActivity ── AgentController ── GatewayRouter ── HttpChatTransport
                     │                   │             ├─ OpenAiCodec
                     │                   │             └─ AnthropicCodec
                     │                   └─ RateLimiter
                     └─ AgentTools
                           ├─ WorkspaceTools (SAF / DocumentsContract)
                           │    ├─ WorkspaceSnapshots (app-private undo store)
                           │    └─ TermuxBridge (com.termux.RUN_COMMAND intent)
                           └─ WebFetchTool (HttpURLConnection)

SettingsActivity ── ProviderStore ── SecretStore (Android Keystore AES/GCM)
       └─ ProviderEditActivity
```

- `data/`: provider models, presets, persistent routing settings, encrypted secrets.
- `net/`: provider-neutral message/tool models, wire codecs, HTTP transport, rate limiting and failover.
- `tools/`: constrained workspace and public web tools. `WorkspaceLogic` holds the pure glob/grep/edit/command rules and the approval policy (unit tested on the JVM); `WorkspaceTools` does the SAF work and JSON results.
- `agent/`: single-threaded agent loop and atomic private conversation persistence.
- `ui/`: native Android activities and shared lightweight view helpers.

`GatewayMessage` is provider-neutral. OpenAI assistant `tool_calls` and `tool` messages map to Anthropic `tool_use` and `tool_result` content blocks. The Anthropic codec groups consecutive tool results into one user turn as required by the Messages API.

The router invokes enabled providers in order. Round-robin changes only the first provider; remaining providers still form a failover chain. Each provider has an independent fixed-window requests/minute limiter. Calls run on the agent's background executor and UI callbacks return through the main looper.

The Storage Access Framework provides user-granted, revocable tree access without broad storage permission. File operations resolve each path segment below the selected document tree. The app requests no `READ_EXTERNAL_STORAGE` or `MANAGE_EXTERNAL_STORAGE` permission.

Tools that write or run a command require per-call user approval in the chat (`ToolPolicy.APPROVAL_REQUIRED`); `edit_file` shows its diff and `run_command` its exact command in the approval card. Before a mutation, `WorkspaceSnapshots` copies the previous state of the touched paths into app-private storage so `undo_snapshot` can restore it (the undo itself snapshots first, so it is reversible).

`run_command` uses Termux instead of an embedded interpreter, so no runtime dependency is added. The SAF workspace is mirrored to app-specific external storage (Termux cannot read Kakehashi's private storage), the command runs in Termux via the `com.termux.RUN_COMMAND` intent with a `timeout`-wrapped bash, the result returns through a `PendingIntent` to `TermuxResultReceiver`, and changed/deleted mirror files sync back through the same snapshot-then-write path. It needs Termux >= 0.109, `allow-external-apps = true`, the `com.termux.permission.RUN_COMMAND` grant, and Termux storage access to the mirror.
