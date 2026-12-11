# Kakehashi: Android AI gateway

A lightweight native Android agent harness with multi-provider chat, OpenAI/Anthropic-compatible APIs, failover routing, rate limits, an optional HTTP proxy, and tools scoped to a user-selected workspace folder.

## Features

- **Native Kotlin app:** one Android module, platform views, no runtime UI/network framework and no third-party runtime dependencies.
- **Providers:** OpenAI, Anthropic, Google Gemini, Groq, OpenRouter, DeepSeek, Mistral, xAI, NVIDIA NIM, Ollama, plus custom OpenAI- or Anthropic-compatible endpoints.
- **Small OmniRoute-style gateway:** ordered fallback, round-robin starting provider with failover, per-provider requests/minute limits, and an optional HTTP(S) proxy.
- **Agent loop:** up to ten model/tool rounds per message. Supports parallel tool calls in the model response and keeps the full transcript for follow-up messages.
- **Workspace tools:** list, read, write, append, and delete text files inside a folder selected with Android's Storage Access Framework. Parent-directory creation, traversal protection, and file size limits are built in.
- **Web fetch:** public HTTP(S) pages and text resources, with timeouts and response limits. Tool calls and results appear in the chat.
- **Local privacy:** API keys are encrypted with a device-bound Android Keystore AES/GCM key. Conversations are stored only in app-private storage. Android backup is disabled.

## Build the APK

Requirements: JDK 17, Android SDK Platform 37, and Git. The build uses the same Gradle (9.9.1) and Android Gradle Plugin (9.5.1) versions as Nagisumi, so a machine that builds Nagisumi needs no new downloads.

```bash
git clone https://github.com/PouryaFA81/kakehashi.git
cd kakehashi
./gradlew testDebugUnitTest assembleDebug
```

Set `ANDROID_HOME` if the SDK is not in the standard location. In Android Studio, open this directory, allow Gradle to sync, then choose **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

The debug APK is created at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

## Install on a phone

1. On the phone, enable **Developer options** and **USB debugging**, then connect it to the laptop.
2. Confirm the phone's USB debugging prompt.
3. Install Android SDK Platform-Tools on the laptop and run:

```bash
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Alternatively, copy `app-debug.apk` to the phone and open it. Android will ask permission to install apps from that source. The debug APK is for testing, not Play Store distribution.

## Configure the gateway

1. Open **Settings** in the app.
2. Edit a provider: enter its API key, model, base URL, and rate limit, then enable **Include in routing**.
3. Drag-free ordering: use **↑** and **↓** to set the fallback order. Choose **Fallback chain** or **Round robin + failover**.
4. Optionally enter an HTTP proxy host and port, then save routing.
5. Return to chat and tap **Choose workspace**. Select a folder and grant read/write access.
6. Ask the agent to inspect or modify the workspace. Every tool call and its result is displayed.

### Endpoint conventions

- OpenAI-compatible base URL example: `https://api.openai.com/v1`. The app appends `/chat/completions`.
- Anthropic-compatible base URL example: `https://api.anthropic.com`. The app appends `/v1/messages` and sends `anthropic-version: 2023-06-01`.
- Ollama's OpenAI-compatible endpoint is usually `http://HOST:11434/v1`. On an emulator, `10.0.2.2` refers to the host computer. On a physical phone, use the computer's LAN address and make sure Ollama listens on that interface.
- HTTPS is strongly recommended. Cleartext HTTP is enabled intentionally for local model servers; do not send API keys over unencrypted HTTP.

## Safety and limits

- File tools can modify or delete content inside the selected workspace. Review tool arguments and results, and keep a backup or use version control.
- The workspace is limited to the granted document tree. Absolute paths, `..`, and other path traversal forms are rejected.
- Text reads are limited to 256 KiB, writes to 1 MiB, listings to 200 entries, and web responses to roughly 512 KiB.
- Tool results and web pages are treated as untrusted content in the system prompt. Do not paste credentials into chat or workspace files sent to a provider.
- Chat responses stream token by token (per-provider toggle in Edit provider for endpoints that cannot stream). If no first token arrives within the first-token timeout (Settings → Routing, 30 s by default), the attempt is aborted and failover modes switch provider; reasoning/thinking deltas count as signs of life and refresh that deadline, so a model that is still thinking is not failed over, though a full silent window before anything is shown still fails over; once a token has been shown the answer never switches mid-stream. Stop disconnects the in-flight request. The agent stops after ten tool rounds to avoid unattended loops.
- The optional proxy supports HTTP CONNECT-style proxying through `HttpURLConnection`; proxy authentication and SOCKS are not included.
- Provider models change over time. Edit the model name if a preset is no longer available from that provider.

## Development

```bash
./gradlew testDebugUnitTest  # JVM protocol, routing, and path tests
./gradlew lintDebug          # Android lint
./gradlew assembleDebug      # Installable debug APK
./gradlew assembleRelease    # Unsigned/minified release; signing is required for distribution
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the module map. No API keys, local SDK paths, build outputs, or signing material should be committed.
