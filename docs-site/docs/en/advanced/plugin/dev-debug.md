---
description: "AiVerse Docs — Local Debug Bridge: with developer sideloading enabled, a loopback debug service exposes dev projects, handler calls, plugin logs, reload and headless WebView page debugging."
---

# Local Debug Bridge

When developer sideloading is enabled, AiVerse opens a loopback (`127.0.0.1`) debug bridge that exposes running development plugins in the app (the real plugin process, host APIs, page bridge and WebView) to the container terminal. AI and test scripts can invoke handlers/hooks, read plugin logs, trigger reloads, and open pages in a headless WebView to run JavaScript and take screenshots.

> First turn on developer sideloading under **Settings → Plugins → Developer sideload** and enable the development project. Turning sideloading off stops the bridge and removes the discovery file.

## Discovery file and authentication

The bridge listens only on a random `127.0.0.1` port, generates a random token on each start, and writes the port and token to:

```text
~/.aiverse/run/plugin-dev-bridge.json
```

The container's `~/.aiverse` and the app config directory share one bind mount, so AI in the container terminal can read this file directly. Every request must carry `X-Aiverse-Dev-Token`; the CLI reads the file automatically.

## Commands

When starting the bridge, the app extracts a single-file CLI to `~/.aiverse/lib/plugin-dev/dev-cli.mjs` (repository source: `app/src/main/assets/plugin-dev/dev-cli.mjs`). Run it in the container terminal with `node ~/.aiverse/lib/plugin-dev/dev-cli.mjs`. Inside a plugin project directory it reads `id` from `plugin.json`; elsewhere pass `--project <dir name|plugin ID>`.

| Command | Description |
| --- | --- |
| `status` | Lists dev projects, enabled state, pages/tools/hooks and the page dev server port |
| `invoke <handler>` | Invokes a plugin handler: `--method tool.invoke` (default) / `hook.invoke` / `ui.invoke` etc., `--args '<json>'` or `--args-file <file>`, `--timeout <ms>` |
| `logs` | Reads recent plugin logs: `--since <seq>`, `--limit <n>`, `-f` to follow new entries |
| `reload` | Reloads the dev project and waits for the build result |
| `page open [page]` | Opens a plugin page in a headless WebView and waits for load; omit `page` for the config page or first page |
| `page eval <js...>` | Runs a JS function body in the debug page (`return` value comes back as JSON) |
| `page snapshot [--mode html\|text\|screenshot]` | Takes a page snapshot; screenshots go to `~/.aiverse/dev-debug/screenshots/` and the path is returned |
| `page close` | Closes the debug page |
| `test <fixture.json>` | Runs fixture cases (calls, error assertions and page eval) |

Examples:

```bash
# In a plugin project directory; save the CLI path as an alias:
# alias aiverse-plugin-dev='node ~/.aiverse/lib/plugin-dev/dev-cli.mjs'
aiverse-plugin-dev invoke tools.echo --args '{"text":"hi"}'
aiverse-plugin-dev invoke hooks.runFinished --method hook --args '{"status":"completed"}'
aiverse-plugin-dev logs -f
aiverse-plugin-dev reload
aiverse-plugin-dev page open config
aiverse-plugin-dev page eval 'return document.title'
aiverse-plugin-dev page snapshot --mode text
```

`invoke` goes through the real plugin runtime in the app: parameter validation, limits, error codes, permission checks and actual tool calls behave identically. After editing source, the app builds and reloads it through the existing sideload flow; a call in flight during reload may fail once and can simply be retried. Debug page instances must be reopened with `page open` after a reload.

## Temporarily overriding host methods (hostMocks)

Some host capabilities need user interaction on the phone (permission dialogs, chat page, file picker) or depend on the Android environment (Shizuku, overlays). A single `invoke` can override those `host.*` methods with `--host-mocks <file>`; methods not listed still use the real host:

```json
{
  "host.shizuku.exec": { "result": { "output": "ok", "exitCode": 0, "truncated": false } },
  "host.chat.sendMessage": { "error": { "code": "CHAT_UI_UNAVAILABLE", "message": "mocked" } }
}
```

- `{"result": <JSON>}`: returns the value as a successful result.
- `{"error": {"code": "...", "message": "..."}}`: throws the host error, so the plugin's `hostCall` rejects.
- Any other JSON value is returned unchanged as a successful result.

Overrides apply only to that call and are cleared afterwards.

## Fixture tests

`test` runs cases in order and exits with code 0 when all pass. It supports handler call cases and page cases:

```json
{
  "plugin": "community.demo-kit",
  "hostMocks": {},
  "cases": [
    {
      "name": "echo returns text",
      "handler": "tools.echo",
      "args": { "text": "hi" },
      "expectResult": { "text": "hi", "length": 2 }
    },
    {
      "name": "unknown handler fails",
      "handler": "tools.nope",
      "expectError": "HANDLER_NOT_FOUND"
    },
    {
      "name": "page title",
      "open": "config",
      "eval": "return document.title",
      "expectValue": "Demo Kit"
    }
  ]
}
```

- `expectResult` / `expectValue` use subset matching: objects compare only listed keys, arrays must have equal length and matching items.
- `expectError` accepts an error-code string or `{ "code": "...", "messageIncludes": "..." }`.
- `hostMocks` may be set at file level (for all cases) or inside a case (overriding top-level entries).
- Page cases: `open` opens a page, `eval` runs JS in the same debug page and `expectValue` asserts the return value.

## Notes on debug pages

- Each dev plugin keeps one WebView in the host outside the regular page cache. Loading follows the [plugin page bridge](/en/advanced/plugin/ui-pages): when the page dev server is running it loads the Vite source URL, otherwise the build output; `aicode.*` calls inside the page hit real host APIs.
- `page eval` runs JS as an async function body; use `return` to produce a result, which must be JSON-serializable. `console.error` / `console.warn` in the page appear in `logs`.
- Debug pages use simplified theme variables (no host palette injected), mainly for verifying interaction and data logic; screenshots are drawn in software, so rendering details may differ slightly from the device.
- The bridge only serves developer-sideloaded `dev-` plugins; turning developer sideloading off stops the service.
