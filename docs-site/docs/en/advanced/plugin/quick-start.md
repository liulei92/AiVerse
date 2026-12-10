# Quick Start

This page walks through creating a **TypeScript + Vue** plugin from the standalone template, then building, sideloading and verifying it for the first time. Source layout and build details are in [TypeScript + Vue Development and Build](/en/advanced/plugin/source-build).

## 1. Create the project

In an environment with Node.js 18+ and npm:

```bash
npx degit yhdmgf/AiVerse/plugins/template my-plugin
cd my-plugin
npm install
```

You can also copy the repository's `plugins/template/` directory by hand. The template depends on the published `@jieapi/plugin-sdk`, so it builds independently of the host repository.

Change the project identity:

| File | What to change |
| --- | --- |
| `plugin.json` | `id`, `publisher`, `repository`, `name`, `description`, `version` |
| `package.json` | `name`, `version` |

`publisher` must equal the first segment of `id`, and `repository` must be your own HTTPS repository URL. Full field rules are in the [manifest reference](/en/advanced/plugin/manifest).

## 2. Build

In the project directory:

```bash
npm run typecheck
npm run build
```

The template produces these runtime files:

```text
my-plugin/
├── plugin.json
├── schemas/
└── dist/
    ├── main.js
    └── pages/
        ├── config.html
        └── assets/
```

The manifest already points `runtime.entry` at `dist/main.js` and `contributes.configPage` at `dist/pages/config.html`. If you move the output, update the manifest paths with it.

## 3. Developer sideload

Sideload is for verifying a plugin during development; `plugin.json` must sit at the root of the project directory. Pure-resource theme packages cannot be sideloaded, use [ZIP import](/en/advanced/plugin/packaging#pure-resource-theme-packages) to verify them instead.

1. In AiVerse open **Settings → Plugins**, tap the settings button in the top-right corner and enable **Developer sideload**.
2. Put the project into `~/.aiverse/plugin-dev/my-plugin/`, including the latest build output.
3. Go back to the plugins page, open the project under the **In development** tab and tap **Install**; once installed, enable it with the switch in the list or on the detail page.

In local mode the sideload directory lives inside the phone container; in remote SSH mode it lives in the user home of the remote server. When the development directory and the sideload directory differ, copy the manifest, the build output and any other referenced files over.

Sideload skips `node_modules`, `.git` and similar directories; runtime dependencies come from **Prepare dependencies**, see [dependency preparation](/en/advanced/plugin/tools-runtime#dependency-preparation). Sideloaded projects never take part in online updates; pull down on the **In development** list to rescan the directory.

## 4. Verify and iterate

Open the configuration page from the plugin detail and confirm the page loads, configuration saves and runtime calls return results. Then call a plugin tool from an AI conversation and approve the tool request when prompted.

Change the source per feature:

| Content | Location |
| --- | --- |
| Runtime entry and handlers | `src/index.ts`, `src/handlers/*.ts` |
| Vue pages | `src/pages/*.vue` plus the sibling `.ts` and `.html` |
| Tool parameters | `schemas/*.json` |
| Capability and entry declarations | `plugin.json` |

While developing, keep running:

```bash
npm run watch
```

Leave **Developer sideload** enabled and the host reloads automatically when build output changes; you can also tap **Reload** on the project detail. The host reads build output only, so edit `src/` and never the generated `dist/`.

Pages and bridge calls must be verified inside AiVerse. When a run fails, use [logging and debugging](/en/advanced/plugin/packaging#logging-and-debugging).

## 5. Package and ship

Once features work, follow [Packaging, Import and Troubleshooting](/en/advanced/plugin/packaging) to produce a `.zip` and verify it on a real device. To add more capabilities, go back to the [capability index](/en/advanced/plugin/#capability-index) and pick the matching reference page.
