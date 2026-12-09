---
title: Task journal format
category: references
tags: [type/runbook, agent/codex]
sources: [user-request, obsidian-wiki-template.zip]
created: "2026-12-08"
updated: "2026-12-08"
---

# Task journal format

Use one file per day under `wiki/journal/YYYY-MM-DD.md`. A new file starts with `# Journal YYYY-MM-DD`. Add it to the [wiki index](../index.md). Get today's date and time using `TZ=Asia/Tehran date +%Y-%m-%d-%H%M`.

Append an entry before the final reply for each request. Preserve earlier entries and include meaningful outcomes from follow-ups.

```markdown
## [agent-name] YYYY-MM-DD-HHMM · Short task title

- **Request** — A concise summary.
- **Outcome** — What was done, answered, or verified.
- **Open** — Anything pending or blocked, when applicable.
- **Decisions** — Relevant decisions or links to durable wiki notes, when applicable.
```
