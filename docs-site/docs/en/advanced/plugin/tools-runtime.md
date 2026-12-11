# AI Tools and Plugin Runtime

AI tools let the model call a plugin's own code, and the same runtime answers hooks and page calls. Register handlers with TypeScript and the SDK; the source style is in [runtime and SDK](/en/advanced/plugin/source-build#runtime-and-sdk). This page covers tool behavior, host interfaces and the wire protocol.

## Declaring tools

Declare `handler` and `inputSchema` under `contributes.tools` and provide a `runtime`; field syntax is in [tool manifest](/en/advanced/plugin/manifest#tools).

`inputSchema` points at a packaged JSON file such as `schemas/echo.input.json`:

```json
{
  "type": "object",
  "properties": {
    "text": {"type": "string", "description": "Text to echo back"}
  },
  "required": ["text"]
}
```

`handler` is a key in the entry script's handler table. The hosted tool name is generated as:

```text
plugin__<sanitized plugin id>__<sanitized tool id>
```

For example `echo` of `demo.hello` appears as `plugin__demo_hello__echo`. Dots and other illegal characters become underscores, and plugins may never shadow built-in tool names.

The first call shows a tool authorization prompt; in PLAN mode plugin tools are treated like external tools. Every call re-evaluates the permission policy and is never waved through because of an earlier approval.

## Runtime entry

`runtime` supports:

| Type | Launch command | Entry suffix |
| --- | --- | --- |
| `javascript` | `node <entry>` | `.js`, `.mjs`, `.cjs` |
| `python` | `python3 <entry>` | `.py` |

`command` overrides the launch command; an array goes straight to `execve` without a shell. Entry files are capped at 2 MiB and the working directory is the plugin's own install directory.

`resident: true` keeps the process out of the 10-minute idle reclamation. Disabling, uninstalling, replacing the version or ending the app process still shuts it down. Resident processes hold memory and container resources continuously, so enable this only for genuine long-running services.

A single tool call times out after 120 seconds. A timeout or process failure ends that call with a tool error; a resident process is not killed just because one call timed out.

## Process protocol

The TypeScript SDK handles messaging; with other languages or a hand-rolled protocol, both sides read and write JSON line by line, one message per line, never spanning lines.

Host to plugin:

| Method | Parameters | Notes |
| --- | --- | --- |
| `tool.invoke` | `{handler, args}` | Runs an AI tool |
| `hook.invoke` | `{handler, args}` | Runs a lifecycle hook |
| `ui.invoke` | `{handler, args}` | A page calls the process via `aicode.invoke`; editor actions may return `edits` |
| `backend.invoke` | `{handler, args}` | Runs backend file, command, terminal and workspace operations |
| `workflow.invoke` | `{handler, args}` | Runs an agent workflow turn, cancellation, compaction or title generation |

The plugin replies with `result` or `error` under the same `id`:

```json
{"jsonrpc":"2.0","id":1,"result":{"text":"hello"}}
{"jsonrpc":"2.0","id":2,"error":{"code":"PLUGIN_ERROR","message":"something failed"}}
```

Processes call the host with `host.*` requests; the SDK's `hostCall` generates the `id` and matches the response. A hand-rolled protocol must distinguish responses from notifications.

Page events use the SDK `emit`, see [plugin events](/en/advanced/plugin/ui-components#plugin-events). A hand-rolled runtime writes a notification line without `id`:

```json
{"jsonrpc":"2.0","method":"plugin.event","params":{"name":"records.changed","payload":{"count":4}}}
```

### UDS binary channel

For high-throughput traffic (`executionBackends` file byte transfers, streamed command output, `pty` terminals and `workflows` stream events), the host injects Unix Domain Socket (`AF_UNIX`) parameters as environment variables when starting the plugin process:

| Variable | Meaning |
| --- | --- |
| `AICODE_IPC_SOCKET` | Unix Domain Socket file path inside the container |
| `AICODE_IPC_TOKEN` | Auth token for the first-frame handshake |

With `definePlugin(...)` from `@jieapi/plugin-sdk`, the SDK listens on `AICODE_IPC_SOCKET` automatically and announces readiness on `stdout` with `{"jsonrpc":"2.0","method":"ipc.ready","params":{"socket":...}}`. Once connected the host immediately sends a `PING` frame carrying `{"token": "..."}` and completes the handshake by replying `PONG`; after that, `hostCall`, `emit`, `backend.invoke` and `workflow.invoke` all prefer the binary channel and fall back seamlessly to NDJSON over `stdin`/`stdout` when it is unavailable.

Binary frames use a 16-byte big-endian header separating scheduling metadata from the raw payload (avoiding Base64 and JSON escaping overhead):

```text
+------------+---------+------+----------+----------+------------+-------------------+-------------------+
| Magic (2B) | Ver(1B) | Type | StreamId | MetaLen  | PayloadLen | Meta (UTF-8 JSON) | Payload (Raw)     |
| 0x4143     | 0x01    | 1B   | 4B (u32) | 4B (u32) | 4B (u32)   | MetaLen bytes     | PayloadLen bytes  |
+------------+---------+------+----------+----------+------------+-------------------+-------------------+
```

- **Frame types (`Type`)**: `REQ (1)`, `RESP (2)`, `ERR (3)`, `STREAM_DATA (4)`, `STREAM_END (5)`, `EVENT (6)`, `PING (7)`, `PONG (8)`.
- **Fragmentation and limits**: `Meta` up to `1 MiB`, one frame `Payload` up to `16 MiB`, default fragment size `64 KiB`. Heavy traffic multiplexes by `StreamId` and writes on a separate queue from control frames, so file or log streams never block cancellation, approvals and other control requests.
- **SDK helpers**: `binaryResult(payload, meta)` returns a `Uint8Array` payload directly; `workflow.invoke` handlers may return an async generator (`async function*`) yielding workflow events one by one; high-frequency deltas can use `createEventCoalescer` for micro-batching.

## host API details

Processes always call `hostCall('host.<method>', {params})`; some page bridge methods take positional arguments, so their call shapes do not transfer directly.

Method names and parameters are typed in the SDK (`HostMethodMap` in `@jieapi/plugin-sdk`): without an explicit generic, method names autocomplete and typos fail at compile time while parameters and return values are inferred. You may still write `hostCall<T>('host.<method>', {params})` to pin the return type, but that form checks only field names and types, not whether the fields belong to that method, so prefer inference.

A hand-rolled protocol must use names the host actually supports; unknown names return `METHOD_UNKNOWN` at runtime. The tables below match the SDK declarations one to one.

### Deprecation and migration

Before removing a `host.*` method the host marks it deprecated: plugins still compile and calls still work, but editors strike the call through and hovering shows the replacement plus the version slated for removal (such as `1.4.0`). Migrate as soon as you see it, because the host only deletes the branch in a later version, after which calls return `METHOD_UNKNOWN`.

`engines.pluginApi` does not rise with each deprecated method — rejecting plugins over one or two deprecated methods would also reject plugins using only unaffected APIs — so deprecation works per method rather than through a global version gate.

### Files

| Method | Parameters | Returns / limits |
| --- | --- | --- |
| `host.fs.read` | `{path}` | `{content, size}`; up to 512 KiB per call |
| `host.fs.write` | `{path, content}` | Atomic write; content up to 1 MiB |
| `host.fs.list` | `{path}` | `{entries: [{name, isDir, size}]}`; up to 500 entries |
| `host.fs.stat` | `{path}` | `{exists, isDir, size}` |
| `host.fs.delete` | `{path}` | Deletes a file or directory |
| `host.fs.mkdir` | `{path}` | Creates a directory including parents |
| `host.fs.rename` | `{from, to}` | Moves or renames; returns `FILE_EXISTS` when the target exists |
| `host.fs.copy` | `{from, to, overwrite?}` | Copies a file or directory; `overwrite` defaults to false |
| `host.fs.append` | `{path, content}` | Appends text; at most 1 MiB total |
| `host.fs.readBinary` | `{path}` | `{base64, size}`; up to 512 KiB per call |
| `host.fs.writeBinary` | `{path, base64}` | Base64 write; up to 1 MiB decoded |

Host file paths follow the same rules as the [page file interface](/en/advanced/plugin/ui-pages#files) and accept real paths, `~` and `data://`. Processes also get `AICODE_DATA_DIR` and `AICODE_WORKSPACE` environment variables; over SSH, `host.fs.*` operates on remote paths while the process's own file operations stay inside the phone container.

### Commands and terminal

| Method | Parameters | Returns / limits |
| --- | --- | --- |
| `host.bash` | `{command, timeout?}` | `{output, exitCode, truncated}`; default 30 seconds, range 1–300; command up to 4000 characters |
| `host.terminal.run` | `{command, title?}` | `{tabId, state}`; command up to 4000 characters |
| `host.terminal.poll` | `{tabId, offset}` | `{output, offset, state, exitCode?, truncated}`; only the latest 128 KiB is kept |
| `host.terminal.stop` | `{tabId}` | Sends Ctrl-C, closes after 2 seconds without exit |
| `host.terminal.close` | `{tabId}` | Closes the tab |
| `host.terminal.write` | `{tabId, text, appendNewline?}` | Writes input; text up to 4000 characters |
| `host.terminal.list` | none | Lists this plugin's own tabs as `{tabId, title, command, state}` |

Terminal tab ownership, visibility and lifecycle match the [page terminal interface](/en/advanced/plugin/ui-pages#commands-and-terminal).

### Sessions and messages

| Method | Parameters | Returns / limits |
| --- | --- | --- |
| `host.chat.listSessions` | `{includeSubagents?, limit?}` | `{sessions}`; current workspace only, `limit` defaults to 50 with a max of 200 |
| `host.chat.createSession` | `{title?, mode?}` | `{session}`; `mode` is `build` / `plan` only |
| `host.chat.listMessages` | `{sessionId, limit?, before?, after?}` | `{sessionId, messages, hasMore}`; `before` / `after` are exclusive |
| `host.chat.sendMessage` | `{sessionId, text}` | `{sessionId, accepted}`; starts an ordinary AI turn and needs a live chat page |
| `host.chat.setDraft` | `{text, sessionId?, append?}` | `{sessionId?, accepted}`; writes the input box, appends when `append` is true, needs a live chat page |
| `host.chat.stop` | `{sessionId}` | `{sessionId, accepted}`; stops the session's AI turn |
| `host.chat.openSession` | `{sessionId}` | `{sessionId, accepted}`; switches the chat page session |
| `host.chat.getSession` | `{sessionId}` | `{session}` |
| `host.chat.renameSession` | `{sessionId, title}` | Renames; title up to 100 characters |
| `host.chat.pinSession` | `{sessionId, pinned}` | Pins or unpins |
| `host.chat.deleteSession` | `{sessionId}` | Deletes the session; needs a live chat page |
| `host.chat.getRunState` | `{sessionId}` | `{sessionId, run}` |
| `host.chat.waitForRun` | `{sessionId, timeoutMs?}` | `{timedOut, run}`; default 120 seconds, range 1–600 |
| `host.chat.listApprovals` | `{sessionId}` | `{tool, question, plan}` |
| `host.chat.resolveToolApproval` | `{sessionId, requestId, choice}` | `once` / `always` / `reject` |
| `host.chat.resolveQuestion` | `{sessionId, requestId, answers}` | Answers `AskUserQuestion` |
| `host.chat.resolvePlanApproval` | `{sessionId, requestId, choice}` | `approve` / `refine` |

Session scope, message shapes, run state and approval behavior are in the [page session interface](/en/advanced/plugin/ui-pages#sessions-and-messages). Processes can wait with `host.chat.waitForRun` or the `agent.run.finished` hook; `sendMessage` only queues and never waits for the AI. `sendMessage` / `stop` / `openSession` / `deleteSession` need a live chat page, otherwise `CHAT_UI_UNAVAILABLE`.

### System, secrets and network

| Method | Parameters | Returns / limits |
| --- | --- | --- |
| `host.notify` | `{title, body, key?}` | Title up to 100 characters, body up to 1000, `key` up to 64; the same `key` replaces the previous notification |
| `host.tip` | `{title?, text, action?{label, handler}}` | Title up to 80 characters, text up to 500, button label up to 24; one live tip per plugin, queue of 3 |
| `host.app.isForeground` | none | Whether any app Activity is STARTED |
| `host.clipboard.read` / `write` | `{}` / `{text}` | Clipboard text, capped at 1 MiB |
| `host.share.text` | `{text, title?}` | Opens the system share sheet; text up to 100000 characters |
| `host.ui.openUrl` | `{url}` | http/https only, up to 4096 characters |
| `host.app.info` | none | Package name, version, SDK, language, foreground state |
| `host.log` | `{level, message, tag?}` | Writes host logs; body up to 2000 characters |
| `host.secrets.get` / `set` / `delete` | `{key}` / `{key, value}` / `{key}` | Encrypted key-value store; values up to 64 KiB |
| `host.secrets.list` | none | `{keys}` with key names only |
| `host.http.request` | `{url, method?, headers?, body?, timeout?}` | `{status, headers, body, truncated}`; no redirect following, no credential injection |

`host.http.request` accepts http/https only; URLs up to 4096 characters, at most 64 headers with controlled ones such as Host/Content-Length forbidden, request and response bodies up to 1 MiB each, and timeouts from 1 to 60 seconds.

### Tools and MCP

| Method | Parameters | Returns / limits |
| --- | --- | --- |
| `host.tools.list` | `{includeSchema?}` | `{tools}`; up to 200 entries with descriptions up to 500 characters; `includeSchema` true adds parameter schemas |
| `host.tools.execute` | `{name, arguments, sessionId?, context?, timeoutMs?}` | Tool result; built-in / MCP tools only, suspends for approval on ASK |
| `host.tools.pending` | `{sessionId?}` | `{approval}`; `approval` is `null` with no pending request |
| `host.tools.resolve` | `{requestId, choice}` | `{ok}`; `choice` is `once` / `always` / `reject` |
| `host.mcp.status` | none | `{servers}` connection states |

### Specialized interfaces

| Interface | Reference |
| --- | --- |
| `host.model.*`: model lists, handles and streaming requests | [model handles and streaming calls](/en/advanced/plugin/model-handles#page-and-process-interfaces) |
| `host.providers.*`: register this plugin's provider and maintain its models and credentials | [maintaining models and credentials](/en/advanced/plugin/shizuku-providers#models-and-credentials-maintained-by-the-plugin) |
| `host.shizuku.exec`: Android system commands | [Shizuku](/en/advanced/plugin/shizuku-providers#shizuku) |
| `host.overlay.*`: overlay management and messages | [process interface](/en/advanced/plugin/overlay#process-interface) |

### Port forwarding

| Method | Parameters | Returns / limits |
| --- | --- | --- |
| `host.ports.forward` | `{port, host?, localPort?}` | `{id, localPort, remoteHost, remotePort, url, direct}`; `host` defaults to `127.0.0.1`, `localPort` shifts upward when occupied, trust the returned value |
| `host.ports.close` | `{id}` | `{closed}`; only forwards created by this plugin |
| `host.ports.list` | none | This plugin's forward array |

`host.ports.forward` maps `host:port` as seen from the remote server onto `127.0.0.1:localPort` on the phone, reusing the host's established SSH connection so plugins never touch server credentials. It binds `127.0.0.1` only and never exposes the LAN; repeating the same target for one plugin reuses the existing forward; each plugin gets 8 and the global cap is 32.

In local container mode the container shares the app's network namespace and needs no tunnel: it returns `direct: true` and `url` is reachable directly. Over SSH the target is probed first, returning `TARGET_UNREACHABLE` immediately when nothing listens or the server sets `AllowTcpForwarding no`; disconnecting or switching environments reclaims forwards centrally so nothing lingers across connections.

### Workspaces and external sessions

Active plugins declaring `contributes.executionBackends` or `contributes.sessions` can incrementally maintain their workspaces and external session groups through the methods below (`backendId` / `sourceId` must belong to the current plugin and accept a local ID or `<plugin-id>:<local-id>`):

| Method | Parameters | Notes |
| --- | --- | --- |
| `host.workspaces.upsert` | `{backendId, workspaces}` | Inserts or updates workspaces by the required `id`; up to 500 per call |
| `host.workspaces.remove` | `{backendId, workspaceIds}` | Removes workspaces of that backend by ID |
| `host.workspaces.set` | `{backendId, workspaces}` | Replaces the backend's whole workspace list |
| `host.sessions.upsert` | `{sourceId, sessions}` | Inserts or updates external session summaries by `sessionId` (partial diff) |
| `host.sessions.remove` | `{sourceId, sessionIds}` | Removes the given external sessions by `sessionId` |
| `host.sessions.replaceAll` | `{sourceId, sessions}` | Replaces the source's whole session list (first fetch or resync) |
| `host.sessions.setLoading` | `{sourceId, loading}` | Sets the loading indicator of the external session group |
| `host.sessions.setError` | `{sourceId, error}` | Sets or clears the group's error state (pass `null` to clear) |
| `host.sessions.setThinking` | `{sourceId, sessionId, visible, text?}` | Controls the waiting bubble and text in the external session chat page |

Each `WorkspaceItem` in `workspaces` has the required `id`, `name`, `path`, plus optional `group`, `available` (default `true`) and a nested `capabilities` object (optional booleans `createChild`, `delete`, `git`); capability fields never sit at the top level. For example:

```json
{
  "backendId": "cloud-box",
  "workspaces": [{
    "id": "demo",
    "name": "Demo",
    "path": "/srv/demo",
    "group": "cloud",
    "available": true,
    "capabilities": { "createChild": true, "delete": false, "git": true }
  }]
}
```

Remove entries with `host.workspaces.remove({backendId: 'cloud-box', workspaceIds: ['demo']})` — the parameter is `workspaceIds`, not `ids`. `visible` in `host.sessions.setThinking` is a required boolean.

External session summaries may carry metadata such as `workflowId`, `backendId` and `workspaceId`, letting the host route a continued conversation into the matching workflow. `readMessages` returns `createdAt` as the time field, and paging `nextCursor` may be any JSON value (object, array, string, number, boolean or `null`); pass it back verbatim as `cursor` on the next read instead of stringifying it:

```json
{
  "messages": [{
    "id": "m1",
    "role": "assistant",
    "createdAt": 1700000000000,
    "blocks": [{ "type": "text", "text": "Hello" }]
  }],
  "hasMore": true,
  "nextCursor": { "page": 2, "boundary": ["m1", 123] }
}
```

#### Native structured questions in external sessions (runtime only)

`host.sessions.requestQuestion` / `host.sessions.cancelQuestion` are for plugin processes only; the page bridge offers no counterpart. `sessionId` must be a registered composite `<sourceKey>|<sessionId>` and never a bare `sessionId`; questions render as native single/multi select cards, and users may add a free-form "other" answer per question.

| Method | Parameters | Returns |
| --- | --- | --- |
| `host.sessions.requestQuestion` | `{sessionId, requestId, questions, timeoutMs?}` | Waits for the user; `{requestId, sessionId, status, answers?, reason?}` |
| `host.sessions.cancelQuestion` | `{sessionId, requestId}` | `{requestId, sessionId, status, cancelled}` |

- `questions` holds 1–4 questions with 2–4 options each; `multiSelect` defaults to `false`. `timeoutMs` is clamped to between 5 seconds and 10 minutes, default 5 minutes.
- Requests dedupe by `requestId` within one plugin and session: repeating while still pending ends with a `REQUEST_EXISTS` error, and retrying soon after a terminal state returns `already_resolved` with `previousStatus` without showing another card or resending answers. The terminal dedupe cache holds about 60 seconds and up to 128 entries.
- Answers reach only the original suspended call, once. Tapping "supplement" returns `dismissed`; a timeout returns `timeout`; remote withdrawal, session removal, plugin disable/reinstall or a backend/workspace change returns `cancelled` with `reason`. `cancelled` from `cancelQuestion` says whether this call actually withdrew: repeating a withdrawal, or cancelling an answered or timed-out question, returns the original terminal state with `cancelled: false` and never overwrites it; an unknown `requestId` returns `not_found`.

```ts
import { sessions } from '@jieapi/plugin-sdk';

const sessionId = 'demo.remote:harness|s1'; // <sourceKey>|<sessionId>
const requestId = 'deploy-choice-1';
const result = await sessions.requestQuestion({
  sessionId,
  requestId,
  questions: [{
    question: 'Choose a deployment mode',
    header: 'Deploy',
    options: [
      { label: 'Replace', description: 'Swap in the current version directly' },
      { label: 'Canary', description: 'Shift a small slice of traffic first' }
    ]
  }],
  timeoutMs: 120000
});

if (result.status === 'answered') {
  // Only this call receives answers; retries with the same requestId never resend them.
}

// Withdraw while not yet terminal:
await sessions.cancelQuestion({ sessionId, requestId });
```

### Read-only passive subscription

When an external session opens, the host first pulls the latest snapshot through `readMessages`, which may also return `watchCursor` marking the subscription start for that snapshot; it is independent of the paging `nextCursor` and the two never mix. The host then opens a read-only long stream over binary IPC with `watchMessages`:

```json
{
  "sourceId": "harness",
  "sourceKey": "demo.remote:harness",
  "sessionId": "s1",
  "afterCursor": { "seq": 120 }
}
```

`afterCursor` comes from the previous `readMessages.watchCursor` or the last subscription block and may be omitted on the first call. The handler returns streamed blocks:

```json
{
  "type": "upsert",
  "message": {
    "id": "m1",
    "role": "assistant",
    "createdAt": 1700000000000,
    "blocks": [{ "type": "text", "text": "Hello" }]
  },
  "cursor": { "seq": 121 }
}
```

| Field | Required | Notes |
| --- | --- | --- |
| `type` | Yes | Only `upsert` is supported; other types are ignored by the host |
| `message.id` | Yes | Stable message ID used for merging and dedupe; blocks without it or blank never reach the chat |
| `message` | Yes | Whole message; the body may be a snapshot still accumulating, and a later block with the same ID replaces it in place |
| `cursor` | No | Ordering position after this event, any JSON; the host stores it without interpreting and passes it back verbatim as `afterCursor` after a reconnect |

Subscription semantics:

- enabled only when binary IPC is available; without the channel or without the declared handler the host falls back to `readMessages` paging without errors or affecting older plugins;
- the host merges snapshots and deltas and dedupes by ID; repeated or already applied cursors never write an updated body back to an old value. Prefer a unique cursor per event and, when batching, attach the cursor only to the last event;
- cancelling unsubscribes the stream only (the SDK aborts `context.signal`) and never sends or stops remote work; release remote listeners on `signal.aborted`;
- when a turn starts locally via `startTurn` the host pauses the subscription, then re-reads the snapshot and reconnects from the new `watchCursor`; after leaving or switching sessions, late events of the old session are dropped;
- the host binds source identity; once a summary is removed or the backend/workspace changes, it accepts no more old bodies and registers no more old attachments.

Minimal handler (pseudocode, no third-party dependencies):

```js
'sessions.readMessages': async (args) => ({
  messages: await remote.read(args.sessionId, args.cursor),
  nextCursor,
  watchCursor: currentPosition
}),

'sessions.watchMessages': async function* (args, context) {
  const queue = remote.subscribe(args.sessionId, args.afterCursor);
  try {
    while (!context.signal.aborted) {
      const event = await queue.next();
      yield {
        type: 'upsert',
        message: event.message, // { id, role, createdAt, blocks }
        cursor: event.cursor
      };
    }
  } finally {
    queue.close();
  }
}
```

`handlers.watchMessages` requires an app build that implements the interface; plugins without the handler keep plain paged reads.

### Workflow attachments and historical attachments

Once a workflow declares `capabilities.attachments: true`, the host passes this turn's attachment descriptors in `startTurn.attachments`: `[{ id, name, mimeType, size, isImage }]`. `id` is an opaque handle carrying no real path and granting no arbitrary file access; read it in chunks with the method below, echoing the current turn's `turnId`, and the handle expires as soon as the turn ends, is cancelled or the plugin is disabled:

| Method | Parameters | Returns / limits |
| --- | --- | --- |
| `host.workflows.readAttachment` | `{attachmentId, turnId, offset?, maxBytes?}` | `{data, offset, size, eof, name?, mimeType?}`; `data` is Base64, up to 256 KiB per chunk; `turnId` must be the current `startTurn` ID, `offset` must match the request, and `eof: true` means finished |

The same image appearing in both the image and attachment lists yields a single handle; sessions with the attachment capability never put phone paths into `userRequest`. Workflows without the capability fail explicitly on attachments instead of sending text and silently dropping files.

Attachment blocks in external session history may carry stable identity: `{ type: "attachment", id: "a1", name, mimeType, size }` (likewise for `file` / `image`). With `handlers.readAttachment` declared on the session source, the native chat renders such blocks as tappable attachment cards and calls the handler on tap:

```json
{
  "sourceId": "harness",
  "sourceKey": "demo.remote:harness",
  "sessionId": "s1",
  "messageId": "m1",
  "attachmentId": "a1",
  "offset": 0,
  "maxBytes": 262144
}
```

The handler returns `{ data, offset, size, eof, mimeType? }` under the same rules as `host.workflows.readAttachment`: Base64 `data`, at most 256 KiB per chunk, `offset` echoed from the request, total size no more than 32 MiB, and the last chunk carrying `eof: true` with a length matching `size`. The host calls only with `messageId + attachmentId` from loaded messages and never accepts `path` / `url`; without the handler or with blocks missing `id`, older plugins keep showing `[Attachment: name]` text, and read failures only notify the user without polluting history.

### Execution backend handler parameters

Backend calls dispatch through `backend.invoke` with `args.backendId` holding the full backend ID. A backend `fs` handler and a plugin's `host.fs.*` are two different interfaces, so never mix operation names or parameters.

The formal `fs` `op` values are `readFile`, `writeFile`, `readBytes`, `writeBytes`, `listFiles`, `listFilesRecursive`, `stat`, `fingerprint`, `permissions`, `resolvePath`, `delete`, `deleteRecursively`, `rename`, `copy`, `move`, `mkdirs`. Every operation carries `path`; the rest are:

| Operation | Extra parameters |
| --- | --- |
| `writeFile` | `overwrite: boolean`, `encoding: string`; content travels as a binary payload |
| `writeBytes` | `overwrite: boolean`; bytes travel as a binary payload |
| `readBytes` | optional `maxBytes: number` |
| `listFilesRecursive` | `maxDepth: number` |
| `resolvePath` | `followFinalLink: boolean` |
| `rename` | `newPath: string` |
| `copy`, `move` | `newPath: string`, `overwrite: boolean` |

`permissions` is a formal operation name; the host currently reads permissions from the `permissions` field of a `stat` result. `readFile` / `readBytes` may return content as a binary payload, while metadata operations such as `stat` / `listFiles` return JSON. File watching and plugin backend port forwarding are not open yet: manifest `fileWatch` / `portForward` may only be omitted or `false`, and declaring `true` does not enable them.

`exec` and `execStream` receive `{backendId, command, projectPath?, timeoutMs, unbounded?}`; the working directory field is `projectPath` and timeouts are in milliseconds. `unbounded: true` widens output limits for a synchronous request and never means unlimited time. Synchronous results are `{output, exitCode, truncated?}`; streamed commands return text chunks with an exit frame `{type: 'exit', exitCode}`.

`terminal` operations are currently `start`, `status`, `send`, `write`, `writeBytes`, `read`, `stream`, `list`, `close`. `start` takes `command` plus optional `title` / `notify` / `sourceSessionId` / `ownerPluginId`; everything except `start` / `list` takes `tabId`, `send` also needs `input` with `appendNewline`, `write` needs `text`, and `writeBytes` uses a binary payload. Do not use unopened operations such as `open` / `resize`.

### Tool catalog and delegated execution

`host.tools.list({includeSchema?})` returns host-registered tools: `name`, `description`, `type` (`builtin` / `mcp` / `plugin`), `permissionPolicy` (such as `ask`, `auto_approve`) and `capabilities`. `includeSchema: true` adds `inputSchema`; entries are omitted without error when one schema exceeds 64 KiB or all exceed 256 KiB. At most 200 entries are returned.

`host.tools.execute({name, arguments, sessionId?, context?, timeoutMs?})` hands one tool call to the host:

| Item | Behavior |
| --- | --- |
| Tool scope | Built-in and MCP tools only; the `plugin__` prefix returns `TOOL_NOT_ALLOWED` and unknown tools return `TOOL_NOT_FOUND` |
| Session-bound tools | `askUserQuestion`, `planMode`, `goalStatus`, `todo`, `task`, `messageParent` depend on a chat session and return `TOOL_NOT_ALLOWED` here |
| Session namespace | `sessionId` defaults to `plugin:<plugin-id>`; only that session or its `:` sub-sessions work, anything else returns `SESSION_FORBIDDEN` |
| Context | `context` accepts `path`, `selection`, `language`; `projectRoot` is always the current workspace |
| Timeout | `timeoutMs` defaults to 120000, range 1000–600000, bounding both the approval wait and execution |
| Result | `{status, data?, message?, code?, images?, imagesTruncated?, dataTruncated?}` with `status` being `success` / `error` / `partial` |

`data` above 256 KiB becomes a truncated string with `dataTruncated: true`; result images are `{mimeType, base64, path?}`, and any image above 1.5 MiB or more than 2 MiB in total is dropped whole with `imagesTruncated: true`. `arguments` above 2 MiB returns `PARAM_INVALID`.

When the policy resolves to ASK, `execute` suspends for confirmation; the request never enters the chat page dialog queue and never lights the sidebar pending indicator. Plugins poll `host.tools.pending({sessionId})` and render `approval` in their own page:

| Field | Notes |
| --- | --- |
| `id` | Request ID to pass to `resolve` |
| `toolName` | Tool name |
| `title` / `summary` | Title and summary |
| `details` / `argsPreview` | Details and argument preview, up to 4000 characters each |
| `sessionId` | The plugin session that raised it |
| `rememberablePatterns` | Rememberable scopes; hide "always allow" when empty |
| `rememberDisabledReason?` | Why remembering is unavailable |

On tap, call `host.tools.resolve({requestId, choice})` with `choice` being `once` / `always` / `reject`; `always` only works with non-empty `rememberablePatterns`. `pending` returns requests of the given session only, and `resolve` accepts requests inside the current plugin's session namespace only.

An approval wait times out with `TOOL_APPROVAL_TIMEOUT`, an execution timeout returns `TOOL_TIMEOUT`, a policy denial returns `TOOL_DENIED`, a user refusal returns `TOOL_USER_REJECTED`, and an expired, handled or foreign request returns `APPROVAL_NOT_FOUND`.

A tool call binds the workspace and execution environment captured at dispatch. Switching workspace, local / SSH mode or SSH server during evaluation or the approval wait invalidates the old request; tell the user to re-issue in the new environment and never auto-retry writes. Invalidated requests neither execute nor write "always allow" into the new project.

Pages use `aicode.tools.list` / `execute` / `pending` / `resolve`; call shapes are in the [page tool interface](/en/advanced/plugin/ui-pages#tools-and-mcp). Page approval flows and the model tool loop are in [model handles and streaming calls](/en/advanced/plugin/model-handles#approval-flow).

## Handler conventions

Import `hostCall` from the plugin SDK; registration is in [runtime and SDK](/en/advanced/plugin/source-build#runtime-and-sdk).

Handlers may return strings, numbers, booleans, arrays or objects. Thrown exceptions come back to the AI as tool errors.

```ts
import { definePlugin, hostCall } from '@jieapi/plugin-sdk';

definePlugin({
  handlers: {
    'tools.notify': async (args) => {
      await hostCall('host.notify', {
        title: String(args.title ?? ''),
        body: String(args.body ?? ''),
        key: args.key === undefined ? undefined : String(args.key)
      });
      return {ok: true, logs: ['notification sent']};
    }
  }
});
```

`logs` accepts up to 50 lines of 500 characters each and goes into app logs, never into the tool result shown to the AI.

How a page calls the same handler is in [process calls](/en/advanced/plugin/ui-pages#process-calls). The SDK already handles `ui.invoke`; a hand-rolled protocol missing that method returns `METHOD_UNKNOWN`.

## Preparing dependencies

Never commit `node_modules` or virtualenvs for third-party libraries. Declare dependency inputs instead:

```json
{
  "runtime": {
    "type": "javascript",
    "entry": "dist/main.js",
    "dependencies": {"tool": "npm", "file": "package.json"}
  }
}
```

Or:

```json
{
  "runtime": {
    "type": "python",
    "entry": "main.py",
    "dependencies": {"tool": "pip", "file": "requirements.txt"}
  }
}
```

Tapping **Prepare dependencies** on the plugin detail makes the host create an isolated cache keyed by the fingerprint of the dependency files and lockfile, then link it into the plugin install directory; replacing code never deletes reusable `node_modules` or Python virtualenvs. npm installs `dependencies` only, never `devDependencies`: `npm ci --omit=dev` with a lockfile and `npm install --omit=dev` without. Build-time SDK, TypeScript and bundlers can therefore live in `devDependencies` and need no runtime registry publication, while libraries actually needed at runtime belong in `dependencies` and must be external at build time. The Python runtime prefers the interpreter of the cached virtualenv. Preparation runs in the plugin's own terminal tab (hidden by default), keeps running after leaving the plugin page, persists its result across refreshes and restarts, and never lets a stale task overwrite the state of a newer install if the plugin was replaced or uninstalled meanwhile. When the container lacks node/npm or python3 the host only points to "Environment install" in the terminal and never installs system packages automatically.

## Resident and auto start

Long-running services (a local provider or file watcher, for example) should set `resident: true` and declare an `app.started` hook:

```json
{
  "runtime": {"type": "javascript", "entry": "dist/main.js", "resident": true},
  "contributes": {
    "hooks": [{"id": "boot", "event": "app.started", "handler": "hooks.boot"}]
  }
}
```

`app.started` fires once when the main app process finishes starting, so provide a manual entry when something must run immediately after install. The handler should return soon after initialization while the service keeps running in the process; payload and timeout rules are in [hooks](/en/advanced/plugin/hooks#execution-order-and-timeouts). When the container is not initialized or node/python is missing the hook fails and is logged, and later tool or hook calls still start the process on demand.

## Security boundaries

- Plugin processes rank with Bash and hold file, network and command capabilities inside the container;
- page and host interface limits are no sandbox for the plugin process;
- commands and arguments run verbatim, so never splice unvalidated user input into `command`;
- install plugins from trusted sources only.

## Related

- Intercepting and rewriting tool calls: [lifecycle hooks](/en/advanced/plugin/hooks)
- Pushing events from the process to pages: [page styles, components and events](/en/advanced/plugin/ui-components)
- Registering a process-launched local service as a provider: [Shizuku and plugin providers](/en/advanced/plugin/shizuku-providers)
