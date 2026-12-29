---
description: "Plugin execution backends (contributes.executionBackends): backend.invoke protocol for filesystem, commands, terminal, workspaces and host.workspaces."
---

# Plugin Execution Backends

A plugin can register an execution backend in the host's global `ExecutionBackendRegistry`. Once a model or agent selects that backend, file access, command execution and terminal I/O are forwarded to plugin process handlers.

## Registration and lifecycle

- After a plugin is enabled, the host wraps every `executionBackends[]` item as an `ExecutionBackend` and registers it. Disabling, uninstalling or removing the declaration automatically unregisters it and clears its workspaces.
- Backend ID is `<pluginId>:<localId>` (for example `demo.remote:ssh`); workspaces and `host.workspaces.*` use this full `backendId`.
- A non-empty `executionBackends` requires `runtime`.
- If `handlers.workspaceList` is declared, the host calls it on enable/sync and writes results into the plugin workspace list. The workspace state flow and `refreshWorkspaces()` merge plugin workspaces into the workspace list (local workspaces win on duplicate names), refreshing after registration/changes.
- Selecting, creating or deleting a plugin-backend workspace calls the adapter's `selectWorkspace` / `createWorkspace` / `deleteWorkspace` (handlers `workspaceSelect` / `workspaceCreate` / `workspaceDelete`); a `false` or `null` return falls back to existing flow.
- On version upgrade or disable, the host unloads the old adapter, clears workspaces and registers the new version.

## Process protocol: `backend.invoke`

The host calls a plugin handler with JSON-RPC `method: "backend.invoke"`, preferring binary IPC and falling back to NDJSON (see [Binary IPC](/en/advanced/plugin/binary-ipc)):

```json
{
  "jsonrpc": "2.0",
  "id": "2",
  "method": "backend.invoke",
  "params": { "handler": "backend.fs", "args": { "backendId": "demo.remote:ssh", "op": "readFile", "path": "/repo/README.md" } }
}
```

> SDK `definePlugin()` accepts `backend.invoke` (`SUPPORTED_METHODS` contains all seven methods). The handler's second `context` offers `payload` / `payloadStream` / `signal`. Without the SDK, handle stdin or IPC yourself.

Return values are unwrapped by `unwrapMeta`:

- Under binary IPC, handler return `Uint8Array` or `binaryResult(payload, meta?)` sends `payload` as binary; ordinary objects go into meta (or `{result:{...}}`).
- On NDJSON or meta-only responses, the host reads inner `{result:{...}}`; if there is no inner result and meta is empty, it tries parsing `payload` as UTF-8 JSON.
- `{ "ok": false, "error": { "message": "..." } }` or a JSON-RPC error becomes a host exception with the error code preserved.
- `extractBytes` order: `payload` → `base64` / `payloadBase64` → `content` (UTF-8).

### `handlers.fs`: file operations

Every call's `args` includes `backendId`, `op`, `path`; each `op` adds fields. **`writeFile` / `writeBytes` / `writeStream` send file content as the request binary payload** (legacy handlers may still read `content` / `payloadBase64` in args for NDJSON fallback):

| `op` | Extra args / binary | Host reads |
|---|---|---|
| `readFile` | — | `payload` (bytes as UTF-8), or meta `content` / `base64` |
| `writeFile` | `overwrite`, `encoding`; payload = file bytes | ignored; `ok:false` is failure |
| `stat` | — | `exists`, `isDirectory` / `isDir`, `isFile`, `size`, `lastModified` / `mtime`, `permissions` |
| `permissions` | — | `permissions` (default `---`) |
| `fingerprint` | — | `fingerprint`; `unsupported:true` or missing makes the host fall back to `readBytes` SHA-256 for files ≤ 8 MiB |
| `listFiles` | — | `entries: [{name, isDirectory/isDir, size, lastModified/mtime, permissions}]` |
| `listFilesRecursive` | `maxDepth` | `paths` or `files`; `unsupported:true` or malformed entries cause per-level `listFiles` fallback |
| `readBytes` | optional `maxBytes` | binary payload or `base64` / `payloadBase64` / `content`; over `maxBytes` throws `FileReadTooLargeException` |
| `writeBytes` | `overwrite`; payload = bytes | ignored |
| `readStream` | — | `Flow` / async generator yielding byte chunks (`STREAM_DATA` payloads), for large reads, line reading and local copies |
| `writeStream` | `overwrite`; bytes uploaded with `uploadBinary` (`context.payloadStream`) | meta `bytesWritten`, default return payload length |
| `resolvePath` | `followFinalLink` | `path` (falls back to input `path`) |
| `delete` | — | ignored |
| `deleteRecursively` | — | ignored |
| `rename` | `newPath` | ignored |
| `copy` / `move` | `newPath`, `overwrite` | ignored |
| `mkdirs` | — | ignored |

- Error mapping: `NOT_FOUND` / `ENOENT` → `NoSuchFileException`; `FILE_EXISTS` / `EEXIST` → `FileAlreadyExistsException`; `TOO_LARGE` → `FileReadTooLargeException`; others → `IOException`.
- When `capabilities.filesystem: false`, the host rejects file operations without calling the handler.

### `handlers.exec` / `execStream` / `execHealth`: commands and health

- `exec`: args `{ backendId, command, projectPath?, timeoutMs, unbounded? }` (`timeoutMs` clamped to 1–`CommandEngine.MAX_TIMEOUT_MS`, default 120 seconds; RPC adds 5 seconds). Returns `{ output, exitCode?, truncated? }` (also accepts `stdout` / `content`). With `unbounded:true` the host truncates beyond `MAX_UNBOUNDED_CHARS` and sets `outputTruncated`. Exceptions return `CommandResult("Error: ...", null)` rather than throwing to UI.
- `execStream` (optional): streamed binary call, yielding chunks. A chunk may be `{type:"exit", exitCode}` (or meta with `exitCode`) to signal exit; other chunks take meta `text` or UTF-8 payload and emit `CommandEvent.Line`. If no exit event appears the host adds `Exit(0)`; when binary is unavailable the host falls back once to synchronous `exec`.
- `execHealth` (optional): called by `ensureInstalled()`, args `{backendId}`, 15-second timeout; returns `{ready? | healthy? | ok?}` (default true), `provisioned?`, `shell?`, `message?` / `reason?`. `ready:false` or an error marks the backend failed and throws. Without `execHealth`, commands are considered ready immediately.
- When `capabilities.command: false`, no command handler runs and `runCommand*` returns "current execution backend does not support command execution".

### `handlers.terminal`: shared terminal tabs

Mounted only when `capabilities.terminal: true` and `handlers.terminal` is declared. Every call carries `backendId` and `op`:

| `op` | Args | Return |
|---|---|---|
| `start` | `command`, `title?`, `notify`, `sourceSessionId?` | `{ tabId }`; missing `tabId` is an error |
| `send` | `tabId`, `input`, `appendNewline` | `{ ok? }` (default true) |
| `write` | `tabId`, `text` | `{ ok? }` |
| `writeBytes` | `tabId`, `payloadBase64` | `{ ok? }` (bytes in base64 in args) |
| `read` | `tabId` | `{ exists?, output / text / content }`; `exists:false` returns null |
| `list` | — | `{ tabs: [{id, title?, isBackground?, running?, command?, ownerPluginId?}] }`; entries carrying `ownerPluginId` are skipped |
| `close` | `tabId` | `{ ok? }` |

Terminal calls are blocking `runBlocking(Dispatchers.IO)` wrappers and return `false` / `null` / empty list on failure.

### `handlers.workspaceList` / `workspaceCreate` / `workspaceDelete` / `workspaceSelect`

- `workspaceList` args `{ backendId }`; returns `{ workspaces: [...] }` or `{ items: [...] }`. Each entry must have `id`, `name`, `path` (entries missing `name`/`path` skipped; missing `id` throws `WORKSPACE_INVALID`); optional `available` (default true), `group`, `capabilities: { createChild?, delete?, git? }` (must be booleans, default true; wrong type throws `PARAM_INVALID`). `type` maps to `remote` / `internal` by `isRemoteEnvironment`.
- `workspaceCreate` args `{ backendId, name, parentId? }`; returns a workspace object or `{ workspace }`; invalid/missing fields return null.
- `workspaceDelete` args `{ backendId, workspaceId }`; returns `{ ok? }` (default true).
- `workspaceSelect` args `{ backendId, workspaceId, name, path }`; returns `{ ok? }` (default true).
- These four handlers are called when the host refreshes, selects, creates or deletes workspaces; missing handlers fall back to the existing flow.

## Capabilities

- `capabilities` defaults: `filesystem` true, `command` true, `terminal` false, `fileWatch` false, `portForward` false, `isRemoteEnvironment` true; `workspaceDiscovery` is `scan` / `register` / `hybrid` (default `scan`); `projectConfigLocation` is `workspaceDir` or `appPrivateDir` (default).
- Enabled capability switches require handlers: `filesystem`→`fs`, `command`→`exec`, `terminal`→`terminal`. Terminal-only or workspace-list-only backends must explicitly turn off `filesystem` / `command`.
- **Change in this version**: `fileWatch` and `portForward` are no longer forced to `false` by the adapter; the manifest value is passed through to `BackendCapabilities`. However the execution backend protocol currently has **no** file-watch or port-forward handler; setting them true only flips capability bits, with no plugin call channel. File watching still uses page bridge `fs.watch` / local `host.ports.*`.
- `isRemoteEnvironment` decides whether `workspaceList` and `host.workspaces.*` entries without `type` default to `remote` or `internal`.

## `host.workspaces.*` (4, process side)

Requires an enabled plugin, and `backendId` must equal one of this plugin's full backend IDs `<pluginId>:<localId>` (exact match; a local-only id gets `FORBIDDEN`). Workspace lists write to the plugin workspace list, while default models are kept only in memory (not persisted).

| Method | Args | Return |
|---|---|---|
| `host.workspaces.set` | `backendId`, `workspaces` (also accepts `items`) | Replace all workspaces of the backend; `{ ok: true, count }` |
| `host.workspaces.upsert` | same | Merge by `id`; `{ ok: true, count }` |
| `host.workspaces.remove` | `backendId`, `workspaceIds: string[]` | Delete ids; `{ ok: true, count }` |
| `host.workspaces.setDefaultModel` | `backendId`, `workspaceId?`, `providerId`, `model` | Sets the workspace-level (with `workspaceId`) or backend-level (omitted or blank) default model; `{ ok: true, backendId, workspaceId?, providerId, model }` |

- Up to 500 entries; each object needs non-empty `id`, `name`, `path` (otherwise `PARAM_INVALID` / `WORKSPACE_INVALID`).
- `type` accepts `internal` / `external_local` / `remote`, defaults from backend `isRemoteEnvironment`; `available` defaults true; `group` defaults to empty string; `capabilities.createChild` / `delete` / `git` must be booleans (default true).
- `setDefaultModel` additionally requires an enabled plugin with an owned `backendId` (otherwise `PLUGIN_INACTIVE` / `FORBIDDEN`), a `providerId` belonging to this plugin (`plugin:<pluginId>:<localId>`, otherwise `FORBIDDEN`), non-empty trimmed `providerId` / `model` (otherwise `PARAM_INVALID`); `workspaceId` that is not a string or is blank is treated as omitted (backend-level default).
- Default model lookup matches the exact `workspaceId` first and falls back to the backend-level default; it applies to new sessions, the initial model binding of an empty session and Agent provider resolution, after a session's bound model and before the global default model. It takes effect only when the provider is configured, enabled, has a usable key and lists the model; otherwise resolution falls back to the global default. Default models are cleared when the plugin is unloaded, removed from the enabled list or the backend is removed.
- SDK exports `workspaces.upsert(backendId, workspaces)` / `workspaces.set(...)` / `workspaces.remove(backendId, workspaceIds)` / `workspaces.setDefaultModel(backendId, providerId, model, workspaceId?)`.
- Empty `backendId` throws `PARAM_INVALID`; another plugin's backend throws `FORBIDDEN`; disabled plugin throws `PLUGIN_INACTIVE`. Pages have no workspace methods; only the process can call them.
