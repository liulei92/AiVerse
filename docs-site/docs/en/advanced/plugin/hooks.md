# Lifecycle Hooks

## hooks: 18 events

Common payload fields for all hooks: `runId`, `sessionId`, `mode`, `scope`, `agentName` (may be null). Only the four `plugin.*` events carry `{ pluginId, version, ... }` and are **dispatched only to the plugin the event is about**.

### observe (14, default mode)

Dispatched asynchronously; the return value is only used for logging and never affects the main flow. Per-hook timeout 30 seconds.

| Event | When | Extra payload |
| --- | --- | --- |
| `app.started` | App process finished starting; resident plugins use it to initialize | `launchId`, `startedAt`, `appVersion`, `process` |
| `agent.run.started` | a conversation turn starts | `status`, `toolCalls`, `errorCode` |
| `agent.run.finished` | a turn ends (success / failure / cancel) | `status`, `toolCalls`, `errorCode` |
| `agent.request.started` | a model request is about to be sent | `requestId`, `messageCount`, `toolCount`, `estimatedInputTokens` |
| `agent.request.finished` | a model response ends | `requestId`, `status`, `inputTokens`, `outputTokens`, `toolCalls`, `durationMs`, `stopReason`, `errorCode` |
| `agent.tool.started` | a tool call starts executing | `callId`, `toolName` |
| `agent.tool.finished` | a tool call ends | `callId`, `toolName`, `status`, `durationMs` |
| `agent.compaction` | context was compacted | `compacted`, `estimatedInputTokens` |
| `plugin.installed` | install or version replacement finished | `pluginId`, `version`, `installedAt` |
| `plugin.enabled` | after enabling takes effect | `pluginId`, `version` |
| `plugin.disabled` | before disabling takes effect; awaited synchronously (≤ 10 s) | `pluginId`, `version` |
| `plugin.uninstalled` | before uninstalling; install and data directories still accessible; awaited synchronously (≤ 10 s) | `pluginId`, `version` |
| `backup.export.before` | before a full backup is written to the archive (requires `backup`, granted) | `dir` (`data://` path of the staging directory; write files to export there) |
| `backup.import.finished` | after a successful restore (requires `backup`, granted, and a non-empty section for this plugin) | `dir` (`data://` path of the staging directory), `files` (count), `stats` |

At most 8 hook RPCs run concurrently; a hook that fails 3 times in a row is circuit-broken for 60 seconds.

### transform (3, must declare `mode: "transform"` explicitly)

The host waits at the interception point; multiple hooks run sequentially and each receives the value rewritten by the previous one; malformed returns, timeouts or exceptions keep the current value.

| Event | Payload | May return | Timeout |
| --- | --- | --- | --- |
| `agent.tool.before` | `callId`, `toolName`, `arguments` | `{ decision: "allow" \| "deny", reason?, arguments?, delegate?: { handler } }` | 10 s each, 20 s total |
| `agent.tool.after` | `callId`, `toolName`, `status: "success"`, `data` | `{ data }` | 10 s each, 20 s total |
| `agent.http.before` | `url`, `method`, `headers`, `body` | `{ url?, headers?, body? }` | 3 s each, 5 s total |

- `agent.tool.before`: `deny` blocks execution; `arguments` rewrites the arguments (the full permission check runs again afterwards); `delegate` hands execution to the plugin (next section). `reason` ≤ 500 characters.
- `agent.http.before` fires on every actual send (retries and key switches may repeat it); keep it idempotent. Sensitive headers appear only as the placeholder `{{Token}}`; the host restores the real value only if the plugin returns the placeholder untouched and the URL still targets the original origin. Returned `url` ≤ 4096, `headers` ≤ 64 entries with values ≤ 8192, `body` ≤ 4 MiB.
- The returned JSON as a whole is ≤ 256 KiB and only whitelisted fields are accepted.

### review (1, must be `mode: "review"`)

| Event | Payload | May return | Timeout |
| --- | --- | --- | --- |
| `agent.permission.review` | `callId`, `toolName`, `arguments`, `appForeground` | `{ decision: "allow" \| "deny" \| "pass", reason? }` | 5 minutes |

Runs only after the host decides the user must confirm (ASK) and before the dialog; plugins are asked in order, `allow` / `deny` take effect immediately, `pass` moves to the next plugin, and if all pass the UI dialog is shown. A plugin **cannot review its own tools**.
