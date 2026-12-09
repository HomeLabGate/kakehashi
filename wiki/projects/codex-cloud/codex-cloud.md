---
title: Codex Cloud
category: projects
tags: [project/codex-cloud, agent/codex]
sources: [user-request, obsidian-wiki-template.zip]
created: "2026-12-08"
updated: "2026-12-09"
---

# Codex Cloud

This repository hosts the shared [Obsidian wiki](../../index.md). GitHub renders the same Markdown files in a browser. Use the wiki folder as a vault on any device with a local clone.

Agents record every request in the [task journal](../../references/task-journal.md). The [initial setup entry](../../journal/2026-12-08.md) records the first request.

## Android AI gateway — 2026-12-09

The native Android app lives in `app/` on the `kimi/android-ai-gateway` comparison branch. It uses Kotlin, one Gradle module, platform views, and Android/Java APIs without third-party runtime dependencies. The [root README](../../../README.md) documents build/install steps and safety limits; [architecture notes](../../../docs/ARCHITECTURE.md) map the modules.

Implemented scope:

- OpenAI and Anthropic Messages APIs, provider presets, custom compatible endpoints, and visible chat/tool activity.
- Ordered fallback, round-robin with failover, per-provider fixed-window rate limits, and optional HTTP proxying.
- A ten-round agent loop with list/read/write/append/delete workspace tools through the Storage Access Framework, plus bounded public web fetch.
- Android Keystore AES/GCM encryption for provider keys, app-private conversation persistence, and backups disabled.
- JVM codec, routing, rate-limit, path-safety, and loopback HTTP transport tests.

Verification on 2026-12-09: `./gradlew testDebugUnitTest assembleDebug lintDebug assembleRelease` succeeded with 14 passing tests, clean Android lint, and debug/minified release APKs. The release is unsigned; the debug APK is the test artifact.

Build and installation use JDK 17, Android SDK 35, `./gradlew assembleDebug`, and `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Live provider calls and on-device behavior still require the user's provider credentials and phone; no secrets belong in this repository.
