# 外部会话源协议

## 会话源协议

宿主以 `ui.invoke` 调用 `sessionSources[].handlers` 里声明的 handler 名，单次超时 60 秒（`refresh` 20 秒）。

### 宿主 → 插件

| handler | `args` | 插件应返回 |
| --- | --- | --- |
| `listSessions` | `sourceId`, `offset: 0`, `limit: 200` | `{ sessions: [{ sessionId, title, status?, running?, updatedAt?, hostName?, workspaceTitle?, group?, capabilities?, providerId?, model?, executionMode? }], errors?: [{ message }] }` |
| `readSession` | `sourceId`, `sessionId`, `cursor?`, `maxMessages`（1–100） | `{ sessionId, title?, status?, hasMore?, messages: [{ id, role?, createdAt?, status?, blocks: [...] }] }` |
| `sendMessage` | `sourceId`, `sessionId`, `message`（≤ 32000）, `operationId`（幂等键）, `attachments?`（≤ 8 条） | 任意 JSON，表示已接受 |
| `interruptSession` | `sourceId`, `sessionId` | 任意 JSON |
| `createSession` | 由插件自定义 | 任意 JSON |
| `refresh` | `sourceId` | 立即返回，随后用 `host.sessionSource.setSessions` 异步推送 |
| `sessionSource.follow` | `sessionId` | 开始实时跟随时调用；插件随后用 `pushEvent` 推增量 |
| `sessionSource.unfollow` | `sessionId` | 离开会话时调用 |

`sessionSource.follow` / `unfollow` 不在清单里声明，宿主直接按这两个名字调用进程 handler；未实现时静忽略并退化为轮询。

`attachments[]` 每项为 `{ name, mimeType, size, path }`：只给元信息与一个只读路径，不内联文件字节。
插件要用内容时自己 `host.fs.readBinary(path)` 读取，单条消息最多 8 个附件；没有附件时该字段不出现。
纯附件消息的 `message` 可能为空串，插件应优先看 `attachments`。

消息块 `blocks[].type`：`text`（`text`）、`reasoning`（`text`）、`tool`（`name`, `callId`, `status`, `input`, `output`）、`attachment`（`kind`, `name`, `mimeType`, `path`）、`notice`（`text`）；未知类型按 `text` 处理。

### 插件 → 宿主（`host.sessionSource.*`）

| 方法 | 入参 |
| --- | --- |
| `setSessions` | `sourceId`, `sessions`（≤ 1000，字段同上） |
| `setLoading` | `sourceId`, `loading` |
| `setError` | `sourceId`, `error`（字符串或对象，≤ 1000） |
| `setThinking` | `sourceId`, `sessionId`, `visible`, `text?`（≤ 200） |
| `setMessages` | `sourceId`, `sessionId`, `page: { messages: [...], hasMore? }`, `revision?` |
| `pushEvent` | `sourceId`, `sessionId`, `type`: `message` \| `turn-end` \| `tool-start` \| `tool-output` \| `tool-end`（`tool-*` 须带 `callId`） |
