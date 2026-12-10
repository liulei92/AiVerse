# Model Handles and Streaming Calls

Model handles let a plugin call the AI providers the user already configured, without going through the chat page and without starting the host's agent tool loop. They suit scenarios where the plugin orchestrates requests itself, such as team group chats, multi-model comparisons and batch summaries.

A handle only stores "provider + model + default prompt/params" and **never stores conversation history**. Every request carries the full `messages` array, optionally with tool definitions, tool results, reasoning signature snapshots and images; the plugin drives the tool loop and approvals.

## Declare it in the manifest

Declare `contributes.modelAccess` with a purpose in `plugin.json`; see the [manifest reference](/en/advanced/plugin-manifest#modelaccess). The install preview warns that requests count against that provider's usage; without the declaration calls return `MODEL_ACCESS_NOT_DECLARED`.

## Page and process interfaces

The table below uses page-side `aicode.model.*` signatures. Processes call `hostCall('host.model.<method>', {params})` with all arguments in one object:

| Method | Effect |
| --- | --- |
| `listProviders()` | Returns `{providers}` without keys, endpoints or custom headers |
| `listModels({ providerId })` | Returns `{providerId, models}` with context window, capabilities and price metadata |
| `create({ providerId, model, name?, systemPrompt?, params? })` | Returns `{handle}` |
| `close(handleId)` | Returns `{ok}`, cancels the handle's streams so even requests still in preflight never start; process side is `host.model.close({handleId})` |
| `start({ handleId, messages, tools?, systemPrompt?, params? })` | Returns `{streamId}`; events are pulled by `read` |
| `read({ streamId, cursor?, maxEvents?, waitMs? })` | Returns `{events, cursor, done, status?, final?, error?}`; `waitMs` is 0–20000 ms |
| `cancel(streamId)` | Returns `{ok}`, cancels the request while keeping events already produced; process side is `host.model.cancel({streamId})` |
| `stream(options, onEvent)` | Page SDK wrapper over the `start` + `read` loop, invoking the callback and returning the last read result; processes loop by themselves |

`inputTokens` and `outputTokens` from `listModels` may be `null`, meaning no separate input or output cap is known; check for nulls before display or arithmetic.

`params` accepts `reasoningEffort`, `maxOutputTokens` and `temperature`. When the model metadata forbids custom temperature, passing `temperature` returns `PARAM_UNSUPPORTED`; `maxOutputTokens` is clamped to the model output cap.

`tools` only declares which tools the model may use; execution is covered in [tool loop](#tool-loop).

## Message format

`messages` supports three roles, and `content` is always a required string (it may be empty):

| role | Extra fields | Notes |
| --- | --- | --- |
| `user` | `images?` | User input; see [image input and output](#image-input-and-output) |
| `assistant` | `toolCalls?`, `reasoning?`, `providerState?` | Previous model output; echo back verbatim when it carried tool calls |
| `tool` | `toolCallId`, `name`, `images?` | Tool result; `toolCallId` must match one `toolCalls[].id` of a preceding assistant message |

```js
const messages = [
  {
    role: 'user',
    content: 'Look at this error and write the conclusion to notes.md if needed',
    images: [{mimeType: 'image/png', path: '~/workspace/error.png'}]
  },
  {
    role: 'assistant',
    content: '',
    reasoning: 'Read the log first, then decide',
    providerState: {signature: '...', thinkingBlocksJson: '...'},
    toolCalls: [{id: 'call_1', name: 'readFile', arguments: {path: '~/workspace/app.log'}}]
  },
  {
    role: 'tool',
    toolCallId: 'call_1',
    name: 'readFile',
    content: '2026-11-15 10:00:00 ERROR ...'
  }
]
```

- `toolCalls[].arguments` must be an object; `id` and `name` are required, at most 32 calls per message.
- `providerState` is the per-vendor reasoning signature snapshot: both `signature` and `thinkingBlocksJson` are optional, 256 KiB in total. Thinking-capable providers require it echoed back on the next turn, otherwise signature validation fails or the reasoning context is lost.
- A `tool` message whose `toolCallId` matches no preceding assistant call returns `PARAM_INVALID`. The echo order must therefore be "assistant (with toolCalls) → tool → next start".
- `reasoning` is capped at 64 KiB; more returns `PARAM_INVALID`.

## Tool definitions

`start.tools` is an array of at most 64 entries with unique `name`:

```json
[
  {"type": "app", "name": "writeFile"},
  {
    "type": "custom",
    "name": "team_vote",
    "description": "Let group members vote on the given options and return local tallies.",
    "inputSchema": {
      "type": "object",
      "properties": {
        "topic": {"type": "string"},
        "options": {"type": "array", "items": {"type": "string"}}
      },
      "required": ["topic", "options"]
    }
  }
]
```

| type | Host behavior | Plugin duty |
| --- | --- | --- |
| `app` | Reads description and parameter schema from the tool registry (built-in or MCP) and forwards them; never executes | After the model returns `toolCalls`, call `aicode.tools.execute` / `host.tools.execute` |
| `custom` | Forwards only `description` and `inputSchema`; never executes | The plugin handles the call itself and builds the `tool` message |

- `app` accepts built-in and MCP tools only. Plugin tools with the `plugin__` prefix return `TOOL_NOT_ALLOWED` and unknown tools return `TOOL_NOT_FOUND`.
- `custom` `name` allows letters, digits, underscores and hyphens, 1–64 characters; `description` up to 600 characters; one `inputSchema` up to 64 KiB and all schemas up to 256 KiB together. Omitting `inputSchema` sends an empty object schema.
- The host only forwards definitions to the vendor function-calling API; it never validates that returned calls exist in `tools` and never continues the loop itself.

## Tool loop

The plugin drives the loop: `start` → read `final.toolCalls` → execute tools → append assistant and tool messages → `start` again. A reusable page-side loop:

```js
async function callWithTools(handleId, messages, tools, onEvent, runTool) {
  for (let round = 0; round < 4; round++) {
    const result = await aicode.model.stream({handleId, messages, tools}, onEvent)
    if (result.status !== 'success') return result
    const calls = result.final.toolCalls || []
    if (calls.length === 0) return result

    messages.push({
      role: 'assistant',
      content: result.final.content || '',
      reasoning: result.final.reasoning,
      providerState: result.final.providerState,
      toolCalls: calls
    })

    for (const call of calls) {
      const output = await runTool(call)
      messages.push({
        role: 'tool',
        toolCallId: call.id,
        name: call.name,
        content: typeof output === 'string' ? output : JSON.stringify(output)
      })
    }
  }
  throw new Error('tool round limit exceeded')
}
```

Key points:

- Append the assistant message before its tool messages; reversed order or a missing assistant message returns `PARAM_INVALID` on `toolCallId` mismatch.
- Echo `providerState` and `reasoning` unchanged so the vendor can continue the reasoning signature.
- `final.toolCalls[].arguments` is an object; if it turned into a string with `argumentsTruncated: true` because it was too long, re-request or skip that call instead of `JSON.parse`-ing a truncated fragment.
- The round cap is the plugin's call. The sample stops at 4 to keep the model from repeating the same tool.

## Delegate to the host (app tools)

`app` tools execute through the host tool interface and reuse the same permission policy as the chat page:

```js
const {tools} = await aicode.tools.list({includeSchema: true})
const result = await aicode.tools.execute(
  'writeFile',
  {path: '~/workspace/notes.md', content: '# Conclusion\n...'},
  {sessionId: 'plugin:demo.team-chat:team-chat', timeoutMs: 120000}
)

if (result.status === 'success') {
  console.log(result.data)
}
```

Tool scope, session namespaces, timeouts and result truncation are covered in [tool catalog and delegated execution](/en/advanced/plugin-tools-runtime#tool-catalog-and-delegated-execution). Convert results into `tool` messages and hand them back to the model.

### Approval flow

When the tool policy resolves to ASK, `execute` does not return immediately but waits for user confirmation. The request only exists in the plugin's own session and **never shows in a chat page dialog or a sidebar pending indicator**, so the plugin page must render its own approval bar:

```js
let approval = null
const timer = setInterval(async () => {
  const pending = await aicode.tools.pending(sessionId).catch(() => null)
  approval = pending ? pending.approval : null
  renderApproval(approval) // hide the bar when approval is null
}, 800)

try {
  const result = await aicode.tools.execute('writeFile', args, {sessionId})
  // finished
} finally {
  clearInterval(timer)
  renderApproval(null)
}
```

Buttons call `aicode.tools.resolve(approval.id, choice)` with `once` / `always` / `reject`; show "always allow" only when `rememberablePatterns` is non-empty. Approval fields, invalidation rules and error codes are in [tool catalog and delegated execution](/en/advanced/plugin-tools-runtime#tool-catalog-and-delegated-execution).

## Image input and output

### Input

`user` and `tool` messages may carry `images`, each with `path` or `base64`:

```js
const messages = [
  {
    role: 'user',
    content: 'Compare these two screenshots',
    images: [
      {mimeType: 'image/png', path: '~/workspace/before.png'},
      {mimeType: 'image/jpeg', base64: '/9j/4AAQSkZJRg...'}
    ]
  }
]
```

| Item | Limit |
| --- | --- |
| Type | `image/png`, `image/jpeg`, `image/webp`, `image/gif`; others return `IMAGE_TYPE_UNSUPPORTED` |
| `path` | Takes precedence over `base64`; read by host file rules (real paths, `~`, `data://`), up to 8 MiB per image and 16 MiB per request |
| `base64` | Up to 1 MiB decoded per image and 2 MiB per request; invalid Base64 returns `PARAM_INVALID` |
| Count | Up to 4 per message and 8 per request |
| Request body | The whole `start` `params` is capped at 3 MiB; more returns `REQUEST_TOO_LARGE` |

The model must accept visual input; check `supportsVision` from `listModels` first. Images only take effect on vision-capable providers, and unsupported ones return an upstream error.

### Output

`final.images` is the array of images the model produced directly, each `{mimeType, base64}`:

```js
if (result.final.images) {
  for (const image of result.final.images) {
    const img = document.createElement('img')
    img.src = `data:${image.mimeType};base64,${image.base64}`
    bubble.appendChild(img)
  }
}
```

One image is capped at 1.5 MiB base64 and 2 MiB per result. Images that do not fit are dropped whole and `imagesTruncated: true` is set; `imageCount` is the raw count the model returned and may exceed `images.length`.

## Events and final result

`events` from `read` may contain:

| Event | Fields | Notes |
| --- | --- | --- |
| `text` | `text` | Content delta; the host merges adjacent deltas |
| `reasoning` | `text` | Reasoning delta |
| `toolCall` | `name` | The model started producing a tool call; the host never executes it and the full call appears in `final.toolCalls` |
| `retry` | `attempt`, `maxRetries`, `error.code`, `error.statusCode?` | Network retry notice |
| `keySwitch` | `index`, `total` | Automatic multi-key switch notice |

`read` returns `done: true` only after the upstream request has ended and every buffered event has been delivered. Even when the request already succeeded, failed or was cancelled, keep reading with the previous `cursor` while events remain unread; `aicode.model.stream` performs this loop for you.

`done: true` carries `status`:

- `success`: `final` fields are in the table below.
- `error`: `error` carries a stable `code`, `message` and optional `partialContent`.
- `cancelled`: cancelled by `cancel`, a page close or a plugin disable.

| `final` field | Notes |
| --- | --- |
| `content` | Body text; truncated above 256 KiB with `contentTruncated` |
| `reasoning?` | Reasoning text; truncated above 64 KiB with `reasoningTruncated` |
| `toolCalls?` | Up to 32; `arguments` is an object, a single call above 64 KiB becomes a truncated string with `argumentsTruncated`, and calls pushing total arguments above 256 KiB are dropped with `toolCallsTruncated` |
| `providerState?` | `{signature?, thinkingBlocksJson?}` to echo into the next assistant turn |
| `images?` / `imageCount?` / `imagesTruncated?` | Model-produced images and the drop marker |
| `stopReason?` / `stopDetail?` | Upstream stop reason |
| `usage` | `input`, `output`, `cachedInput`, `cacheCreation` |
| `durationMs` | Request duration |

`usage` combines with `listModels` prices for cost display.

## Boundaries and limits

- `messages` holds at most 200 entries, one `content` at most 128 KiB, 512 KiB of body text in total; the whole `start` `params` is capped at 3 MiB, more returns `REQUEST_TOO_LARGE`.
- `tools` at most 64; `assistant.toolCalls` at most 32 per message with 64 KiB of arguments in total.
- Handles are stateless; the host stores neither history nor `providerState`. Cross-turn context, the tool loop and approval UI all belong to the plugin.
- Each plugin gets at most 16 handles and 8 concurrent streams; the event buffer holds 1024 entries / 2 MiB and reading too slowly ends the stream with `STREAM_BUFFER_OVERFLOW`.
- A stream with no `read` for 5 minutes is cancelled automatically; finished streams stay readable for 5 minutes.
- A plugin cannot create a handle for a provider it registers itself (`SELF_PROVIDER_FORBIDDEN`), avoiding the recursion where the host calls a plugin service that calls back into the host model API.
- Keys never leave the host; plugins only receive results and metadata. Requests still pass the host `agent.http.before` hook and AI logs, and plugin prompt text enters AI logs (base64 media is redacted).
- When a provider is disabled, deleted or a model is removed, the next request fails; plugins should handle `PROVIDER_DISABLED`, `PROVIDER_NO_KEY` and `MODEL_NOT_AVAILABLE`.

## Common errors

| Code | Meaning |
| --- | --- |
| `MODEL_ACCESS_NOT_DECLARED` | The manifest lacks `contributes.modelAccess` |
| `PROVIDER_NOT_FOUND` / `PROVIDER_DISABLED` | The provider is missing or disabled |
| `PROVIDER_NO_KEY` | No usable key, or every key is cooling down |
| `MODEL_NOT_AVAILABLE` / `MODEL_UNSUPPORTED` | The model is not in the added list, or is not a chat model |
| `HANDLE_NOT_FOUND` / `STREAM_NOT_FOUND` | The handle or stream is gone, cleaned up, or owned by another plugin |
| `HANDLE_LIMIT` / `STREAM_LIMIT` | Handle or concurrent stream cap exceeded |
| `CONTEXT_TOO_LARGE` | Estimated input exceeds the model window, nothing was sent |
| `CURSOR_INVALID` | `cursor` precedes the delivered position or exceeds the buffered tail |
| `STREAM_BUFFER_OVERFLOW` | Event buffer overflowed because reads were too slow |
| `MODEL_ERROR` / `ALL_KEYS_FAILED` | The upstream request failed, or every key is unusable |
| `TOOL_NOT_FOUND` | An `app` tool in `tools` or a `tools.execute` target does not exist |
| `TOOL_NOT_ALLOWED` | A `plugin__` tool was referenced, or a chat-session-dependent tool was called |
| `TOOL_DENIED` / `TOOL_USER_REJECTED` | Rejected by policy or by the user |
| `TOOL_TIMEOUT` / `TOOL_APPROVAL_TIMEOUT` | Execution timed out, or the approval wait timed out |
| `REQUEST_TOO_LARGE` | The whole `start` `params` exceeds 3 MiB |
| `APPROVAL_NOT_FOUND` | The approval expired, was handled, or belongs to another plugin session |
| `SESSION_FORBIDDEN` | `sessionId` is outside the `plugin:<plugin-id>` namespace |
| `IMAGE_TOO_LARGE` / `IMAGE_TYPE_UNSUPPORTED` | The image exceeds size caps or uses an unsupported type |
| `PARAM_INVALID` | Message, tool, image or parameter structure is invalid |

## Related

- Host tool catalog and execution details: [AI Tools and Plugin Runtime](/en/advanced/plugin-tools-runtime)
- Full page bridge method table: [Plugin Pages and Host Interfaces](/en/advanced/plugin-ui-pages)
