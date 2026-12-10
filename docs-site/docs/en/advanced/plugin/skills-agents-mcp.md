# Skills, Subagents and MCP

All three capabilities are pure declarations: the manifest references files inside the package, no `runtime` is needed, and no plugin process starts in the container. They are ideal for packaging existing workflows, review roles or external tools.

## Skills

A skill gives the AI a set of on-demand instructions, in the same `SKILL.md` format as **Settings → Skills**: YAML at the top, instructions in the body.

`skills/project-notes/SKILL.md`:

```markdown
---
name: project-notes
description: Use when the user asks to summarize, archive or review the current discussion, or says "take a note" or "write it into the notes"; append conclusions as entries into NOTES.md
---

Read `NOTES.md` at the workspace root first, keep existing history, then append the conclusions and next steps of the current discussion.
When done, report where it was written and how many entries were added.
```

Manifest declaration:

```json
{
  "contributes": {
    "skills": [{"id": "project-notes", "file": "skills/project-notes/SKILL.md"}]
  }
}
```

Rules:

- the host names plugin skills `plugin-id:content-id`, for example `community.demo-kit:project-notes`; the `name` inside the file is ignored;
- `description` decides when the AI loads the skill and is flattened into one line of the system prompt; state **when to use it**, not just a feature name;
- the body must not be empty;
- skills must not hardcode the plugin install path; over SSH the plugin still lives on the phone, so remote commands cannot reach scripts inside the package. Wrap package logic in a plugin tool when it must be called;
- skill bodies are capped at 512 KiB.

Good skill content: project conventions, release checklists, fixed troubleshooting steps, writing rules for one class of task.

## Subagents

A subagent is an independent session with a chosen toolset, mode and injected context, in the same definition format as **Settings → Subagents**: YAML frontmatter plus a body prompt.

`agents/reviewer.md`:

```markdown
---
name: reviewer
description: Read-only review of the given files or changes, listing problems, risks and suggestions without editing code. Use for a check before the main agent commits
mode: plan
tools: [readFile, list, search]
inject: [base, projectRules]
---

Review the dispatched code read-only and list problems by severity with impact and suggestion.
Attach file path and line number to each item; state explicitly when nothing is found.
```

Manifest declaration:

```json
{
  "contributes": {
    "agents": [{"id": "reviewer", "file": "agents/reviewer.md"}]
  }
}
```

Available fields:

| Field | Notes |
| --- | --- |
| `description` | When to dispatch this subagent, injected into the main agent's subagent list |
| `mode` | `build`, `plan`, `auto`; can only be stricter than the main session, never looser |
| `tools` | Tool allowlist; omitted or empty inherits all tools |
| `disallowedTools` | Tool denylist taking precedence over the allowlist; supports `mcp__server__*` wildcards |
| `inject` | Prompt fragments to inject: `base`, `mainRules`, `skills`, `memory`, `projectRules` |
| `reasoningEffort` | Reasoning effort `low`, `medium`, `high`; omitted inherits the main session |

Two hard limits:

- **`provider` and `model` must not be declared**. They would spend the user's paid channels, so plugin subagents always reuse the main session model. Declaring them rejects the install;
- `mode` can only tighten. For example, a subagent may use `plan` while the main session is BUILD, but must not declare `build` while the main session is PLAN.

The host also names subagents `plugin-id:content-id`, and dispatch must use the full name. The `task` tool is always stripped, so subagents can never nest further subagents.

`inject` values:

| Value | Injected content |
| --- | --- |
| `base` | Compact subagent baseline: tool usage, path conventions, safety boundaries |
| `mainRules` | The main agent's full static rule baseline; use when a subagent must behave exactly like the main agent |
| `skills` | Available skill list, letting the subagent call `loadSkill` |
| `memory` | Global and project memory summaries |
| `projectRules` | Project rules (`AGENTS.md` / `CLAUDE.md`) |

Omitting `inject` uses the default combination `[base, skills, memory, projectRules]`. `base` and `mainRules` may be combined, with `mainRules` first.

## MCP servers

Plugins may provide MCP servers in the existing `mcp.json` format, with the configuration file inside the package, for example `mcp/project-context.json`:

```json
{
  "mcpServers": {
    "project-context": {
      "url": "https://example.com/mcp",
      "headers": {"Authorization": "Bearer <token>"}
    }
  }
}
```

A stdio server:

```json
{
  "mcpServers": {
    "local-tools": {
      "command": "node",
      "args": ["server.js"],
      "env": {"LOG_LEVEL": "info"}
    }
  }
}
```

Manifest declaration:

```json
{
  "contributes": {
    "mcp": [{"id": "project-context", "file": "mcp/project-context.json"}]
  }
}
```

Behavior:

- HTTP and stdio are both supported; stdio starts a process in the current workspace's container or SSH backend;
- the install preview shows MCP names and connection targets;
- contributed server names are namespaced as `plugin__{plugin-id}__{contribution-id}__{original-server-name}`, never overwriting configurations the user created in **Settings → MCP**; on name conflicts the user's configuration wins;
- tools appear in the AI tool list as `mcp__<namespaced-server>__<tool>`;
- disabling, revoking or uninstalling the plugin removes the matching MCP connections and tools;
- `command`, `args` and `env` from stdio configuration are used verbatim to start the process, so only install plugins from trusted sources;
- MCP configuration files are capped at 256 KiB.

The host manages MCP servers over the existing connection path and does not need the plugin `runtime`. When a server itself needs the plugin process (a local service in the same package, for example), declare `runtime` separately and start it from `app.started` or a tool.

Other extension mechanisms and their scenarios are in the [capability index](/en/advanced/plugin/#capability-index).
