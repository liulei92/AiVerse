# Getting Started: Install, Packaging & Troubleshooting

## Package layout and install limits

A plugin is a directory with `plugin.json` at its root:

```text
demo-kit/
├── plugin.json          # the only entry declaration
├── dist/main.js         # runtime entry (needed for tools / hooks / sessionSources / action entries)
├── schemas/echo.input.json
├── pages/panel.html     # page entry
├── skills/hello/SKILL.md
├── agents/reviewer.md
└── mcp/context.json
```

The directory name is free, but the **install directory is named after the manifest `id`**, and all referenced paths are relative to the package root.

### Path constraints

Every value in the manifest that points at a file inside the package (`runtime.entry`, `dependencies.file`, `inputSchema`, `file`, `page`, `pageFile`, image paths in `icon`, `configPage`, overlay `page`) must:

- be non-empty, ≤ 200 characters, and at most 8 levels deep when split on `/`;
- not start with `/` and contain no `\` or control characters;
- have no empty segment and no `.` or `..` segment.

Extensions are also fixed per type: pages `.html` / `.htm`, skills and agents `.md`, tool schemas and MCP `.json`, JavaScript entries `.js` / `.mjs` / `.cjs`, Python entries `.py`, npm dependency files `.json`, pip dependency files `.txt`. At install time the host also checks that the file exists and lies inside the package.

### Archive limits

Each item is checked during install; exceeding any one rejects the whole package:

| Item | Limit |
| --- | --- |
| Archive | 16 MiB |
| Entries | 512 |
| Single entry | 4 MiB |
| Total extracted size | 32 MiB |
| Entry names | No duplicates (case-insensitive); no escaping paths |

Symbolic links and permission bits in the ZIP are ignored; every entry is written as a plain file. Per-content-type limits:

| Content | Limit |
| --- | --- |
| `plugin.json` | 256 KiB |
| Runtime entry | 512 KiB |
| Page HTML (including overlay pages) | 512 KiB |
| Skill / agent Markdown | 512 KiB |
| Tool JSON Schema | 256 KiB |
| MCP config | 256 KiB |
| Manifest icon bitmap | 256 KiB |

## Packaging, install, sideloading and dependencies

### Packaging

```bash
cd demo-kit
zip -r ../demo-kit-1.0.0.zip .          # note the trailing .
python3 -c "import shutil; shutil.make_archive('../demo-kit-1.0.0', 'zip', '.')"
```

`plugin.json` must sit directly at the archive root; if opening the zip shows `demo-kit/plugin.json`, you nested one level too deep. Exclude `node_modules`, `.git`, `.venv`, build caches and local test data.

### Install

"Settings → Plugins → + (top right)" imports a `.zip`: extract and validate → install preview (lists every contribution and authorization) → confirm → written to `plugins/<id>/`. A new version with the same `id` replaces the old one; disabling only turns capabilities off and keeps data; uninstalling removes the plugin directory and `plugins/data/<id>/` (i.e. `data://`).

### Developer sideloading

1. "Settings → Plugins → settings icon (top right)" → enable "Developer sideloading";
2. Put the project directory in the container at `~/.aiverse/plugin-dev/<project>/` (host side: `filesDir/aiverse/plugin-dev/`, always on the device); each directory must contain `plugin.json`. In local mode you can simply let the AI create the project in this directory;
3. Back on the plugins page, open the "Developing" tab and tap "Install" or "Reload"; saving files reloads automatically, pull to refresh rescans.

Sideloading skips `.git`, `node_modules`, `.venv`, `__pycache__`, `.idea` and only accepts regular files; the package limit is 2000 files / 64 MiB, but installation is still subject to the install limits above. Sideloaded plugins do not participate in online updates. In remote SSH mode the directory lives on the remote server.

### Preparing dependencies

When `runtime.dependencies` is declared, "Prepare dependencies" appears in the plugin detail. The host runs a fixed command (never plugin-supplied) inside the local container, in the plugin install directory:

| tool | Command |
| --- | --- |
| `npm` | `npm ci` if `package-lock.json` exists, otherwise `npm install --no-audit --no-fund` |
| `pip` | `python3 -m venv .venv && .venv/bin/pip install --disable-pip-version-check -r <file>` |

When the dependency file changes (by digest) it must be prepared again; if the container lacks node / npm or python3 / venv the UI points to the terminal's environment setup. `node_modules` and `.venv` stay inside the plugin directory so the process can use them directly.

## Store, index and updates

### Index sources

Store index URLs can be added in plugin settings (multiple allowed); the default is `https://raw.githubusercontent.com/yhdmgf/aiverserules/main/index.json`. The index is fetched directly without a mirror; `index.json` ≤ 2 MiB, `schema_version` must be 1, ≤ 5000 entries, `id` unique and valid.

| Entry field | Constraint |
| --- | --- |
| `id` | valid plugin ID |
| `name` / `description` | localized text, ≤ 120 / 2000 |
| `author` | regex `^[\p{L}][\p{L}\p{N}_-]{0,31}$`, Chinese allowed; **must equal the first segment of `id`** |
| `repository` | `https` with host `github.com` |
| `version` | valid semver, no `v` prefix |
| `min_app_version` | valid semver; when higher than the current app version the store marks the entry "Incompatible" and refuses to install |
| `logo` / `homepage` | must be `https` |
| `icon` | optional, built-in icon name |
| `license` | optional |
| `tags` | ≤ 4, no duplicates, from `provider` / `tool` / `skill` / `agent` / `mcp` / `ui` / `integration` / `other` |
| `package_url` | optional, direct package URL |

The "official" mark is decided by whether `author` is on the official allowlist, not by a tag.

### Download and install

If the entry has `package_url` it is downloaded directly; otherwise the host tries two layers in order: first it looks for `{id}_{version}.zip` among the repository's release assets via the GitHub Releases API (this covers the AiCode plugin ecosystem's publishing style, whatever the tag format), and only if that misses does it fall back to the **`packages/` directory on the `main` branch** via the Contents API (when the entry has no `version`, the highest `{id}_*.zip`). Package downloads are accelerated through the mirror prefix configured in the plugin store: the CDN node by default, falling back to a backup mirror then direct access; leave the mirror blank to connect directly. Archives are ≤ 16 MiB. Before installing, the manifest `publisher` must equal the entry `author`, and the manifest `repository` must match the entry; otherwise the install is refused.

### Uploading to the store

The upload button on the in-app store page: pick a `.zip` → on first upload, fill in the "author name" (required, then reused) → anonymous `multipart/form-data` POST (`file` + `uploader`) to `https://api.aivapp.cn/upload` for review. The rest happens on the store server: manual review → written to the repository `packages/{id}_{version}.zip` and `index.json` on the `main` branch. The first segment of `id` in the file name must be the author name and must not start with `aiverse`.

### Submit via Pull Request to the store repository

Besides uploading in the app, you can open a Pull Request directly against the store repository [yhdmgf/aiverseRules](https://github.com/yhdmgf/aiverserules), submitting the source, package, and index entry together. This suits plugins whose source you want public and reviewable, and that you plan to maintain over time.

**Repository layout**

```text
aiverseRules/
├── index.json          # plugin index (plugins array: id / version / package_url, etc.)
├── packages/           # plugin packages, named {id}_{version}.zip
├── sources/            # source unpacked after approval; dir name equals the plugin id
└── icons/              # plugin icons, named {id}.png
```

**Submission flow**

1. Fork the repository and clone it locally:

   ```bash
   git clone https://github.com/<your-username>/aiverseRules.git
   cd aiverseRules
   ```

2. Under `sources/`, create a directory named after the plugin id and add the manifest and source:

   ```text
   sources/<author>.<plugin>/
   ├── plugin.json       # manifest (required)
   ├── dist/main.js      # entry script (per runtime.entry)
   ├── assets/           # static assets (optional)
   └── README.md         # plugin description (recommended)
   ```

3. Package per `runtime.entry` in `plugin.json`: zip the plugin directory as `{id}_{version}.zip` (the zip root contains `plugin.json` directly; do not nest an extra directory) and place it in `packages/`.
4. Add an entry to the `plugins` array in `index.json` (field constraints: [Index sources](#index-sources)); `package_url` points to the package under `packages/`.
5. Branch, commit and push, then open a PR against `main` on GitHub describing the plugin's purpose and required permissions:

   ```bash
   git checkout -b feat/add-<plugin-id>
   git add sources/ packages/ index.json
   git commit -m "feat(plugin): add <plugin-id> v1.0.0"
   git push origin feat/add-<plugin-id>
   ```

**CI checks**

When the PR touches `sources/**`, `packages/**`, or `index.json`, the repository workflow runs three validators in sequence; wait until they are green before asking for review:

| Validator | What it checks |
| --- | --- |
| `validate_index.py` | `schema_version` is 1; `id` matches `author.plugin`; `author` equals the first segment of `id`; version is valid semver; `tags` are allowed; `name` / `description` are non-empty (string or language map) |
| `validate_packages.py` | zip opens; no path traversal, absolute paths, or backslashes; `plugin.json` at root; manifest `id` valid, `publisher` matches the first segment of `id`, `manifestVersion` is 1, `version` valid, `runtime.entry` exists in the package; single file ≤ 2 MB, total ≤ 16 MB, ≤ 2000 files; no forbidden executables |
| `validate_sources.py` | source dir name equals the plugin `id`; contains a valid `plugin.json`; `publisher` matches the first segment of `id`; `manifestVersion` is 1; `version` is valid semver |

**Review criteria**

- The package must contain `plugin.json` with `manifestVersion` 1, and `publisher` matching the first segment of `id`.
- No `.php` / `.exe` / `.sh` / `.so` / `.dex` / `.apk` / `.jar` / `.wasm` / `.class` / `.py` or other executable/script files.
- No path traversal (`..`, absolute paths, backslashes).
- Single file ≤ 2 MB; extracted package ≤ 16 MB.
- Declare only the capabilities the plugin actually needs; do not request unrelated permissions.

> If you prefer not to open a PR, you can package and upload from the plugin management page in the app to enter the review queue; after manual approval it is published to this repository and the source is unpacked under `sources/`.

### Updates

On app start the host silently checks all installed plugins (per source; a failing source is skipped). When upgrades are found, a "N plugin updates available" banner appears at the bottom of the chat; the "Installed" tab offers "Update all", which serially downloads → previews → validates → installs each, and a single failure does not block the rest. Online updates rely on the `version` changing, so always bump it. After the store index changes, pull to refresh.

## Troubleshooting

| Symptom | Common cause |
| --- | --- |
| No `plugin.json` at the archive root | the zip has an extra nested directory |
| `UNSUPPORTED_FIELD` / `UNSUPPORTED_CONTRIBUTION` | a key in the manifest does not exist; the host never ignores unknown fields |
| `FIELD_MISSING: runtime` | tools / hooks / sessionSources present, or a uiEntry has a handler, but no `runtime` |
| `FIELD_INVALID: contributes` | `contributes` written but all 16 items empty |
| `FIELD_INVALID: *.mode` | hook `mode` does not match the event's mode |
| `FIELD_MISSING: contributes.backup` | `backup.*` events or the `backup.data` slot declared without `backup` |
| `FIELD_MISSING: contributes.hooks` | `backup.data` declared without a `backup.export.before` hook |
| `FIELD_INVALID: uiEntries[i]` | `page` / `handler` not exactly one; `settings.*` with a handler; an action slot with `page`; `backup.data` with page / handler / confirm |
| `FIELD_INVALID: uiEntries[i].slot` | more than 2 entries in one slot (1 for `backup.data`) |
| `API_INCOMPATIBLE` | the `pluginApi` range does not include `1.0.0` |
| `FILE_MISSING` | a referenced file does not exist or is outside the package; check case |
| `CONTENT_INVALID` | empty skill / agent body; agent declares `provider` / `model`; schema root is not `type: object`; MCP file has no server; file over its type limit |
| `PLUGIN_RUNTIME_UNAVAILABLE` | container not installed / initialized; initialize it from "Terminal" first |
| `METHOD_UNKNOWN` | a nonexistent `host.*` was called; reconcile with `npm run check:host-methods` |
| `MODEL_ACCESS_NOT_DECLARED` / `SHIZUKU_NOT_DECLARED` / `SSH_NOT_DECLARED` / `OVERLAY_NOT_DECLARED` | the corresponding authorization declaration is missing |
| `SHIZUKU_NOT_READY` / `SHIZUKU_NOT_AUTHORIZED` / `SSH_NOT_AUTHORIZED` / `OVERLAY_DENIED` / `OVERLAY_SYSTEM_PERMISSION_MISSING` | not granted in the plugin detail, or a system precondition is missing (Shizuku not running, no overlay permission) |
| `TOO_LARGE` / `PATH_DENIED` / `PATH_INVALID` | file over the read/write limit, attempt to modify a root, illegal path segment |
| `TOOL_NOT_ALLOWED` | `plugin__` tool or session-bound tool invoked via `tools.execute` |
| `REPOSITORY_MISMATCH` / publisher check failed | store entry and packaged manifest disagree on `repository` / `author` |

Logs: process start, call failures, hook timeouts and circuit breaks, overlay failures all land in the app log — search the plugin ID or `Plugin` under "Settings → Logs". Handlers can return `logs` to write entries explicitly. After editing `plugin.json`, reload or re-import; the host does not watch installed plugins' manifests.
