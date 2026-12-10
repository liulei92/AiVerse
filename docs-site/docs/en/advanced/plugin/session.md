# External Session Source Protocol

## Session source protocol

The host calls the handler names declared in `sessionSources[].handlers` via `ui.invoke`, with a 60-second timeout (20 seconds for `refresh`).

### Host → plugin

| Handler | `args` | Plugin should return |
| --- | --- | --- |
| `listSessions` | `sourceId`, `offset: 0`, `limit: 200` | `{ sessions: [{ sessionId, title, status?, running?, updatedAt?, hostName?, workspaceTitle?, group?, capabilities?, providerId?, model?, executionMode? }], errors?: [{ message }] }` |
| `readSession` | `sourceId`, `sessionId`, `cursor?`, `maxMessages` (1–100) | `{ sessionId, title?, status?, hasMore?, messages: [{ id, role?, createdAt?, status?, blocks: [...] }] }` |
| `sendMessage` | `sourceId`, `sessionId`, `message` (≤ 32000), `operationId` (idempotency key), `attachments?` (≤ 8) | any JSON, meaning accepted |
| `interruptSession` | `sourceId`, `sessionId` | any JSON |
| `createSession` | plugin-defined | any JSON |
| `refresh` | `sourceId` | return immediately, then push asynchronously with `host.sessionSource.setSessions` |
| `sessionSource.follow` | `sessionId` | called when live-following starts; push deltas afterwards with `pushEvent` |
| `sessionSource.unfollow` | `sessionId` | called when leaving the session |

`sessionSource.follow` / `unfollow` are not declared in the manifest; the host calls process handlers by these literal names. If unimplemented they are silently skipped and the host falls back to polling.

Each `attachments[]` item is `{ name, mimeType, size, path }`: metadata plus a read-only path, with no inline bytes.
Plugins that need the content call `host.fs.readBinary(path)` themselves; at most 8 attachments per message, and the field is absent when there are none.
For attachment-only messages `message` may be empty, so plugins should look at `attachments` first.

Message blocks `blocks[].type`: `text` (`text`), `reasoning` (`text`), `tool` (`name`, `callId`, `status`, `input`, `output`), `attachment` (`kind`, `name`, `mimeType`, `path`), `notice` (`text`); unknown types are treated as `text`.

### Plugin → host (`host.sessionSource.*`)

| Method | Params |
| --- | --- |
| `setSessions` | `sourceId`, `sessions` (≤ 1000, fields as above) |
| `setLoading` | `sourceId`, `loading` |
| `setError` | `sourceId`, `error` (string or object, ≤ 1000) |
| `setThinking` | `sourceId`, `sessionId`, `visible`, `text?` (≤ 200) |
| `setMessages` | `sourceId`, `sessionId`, `page: { messages: [...], hasMore? }`, `revision?` |
| `pushEvent` | `sourceId`, `sessionId`, `type`: `message` \| `turn-end` \| `tool-start` \| `tool-output` \| `tool-end` (`tool-*` require `callId`) |
