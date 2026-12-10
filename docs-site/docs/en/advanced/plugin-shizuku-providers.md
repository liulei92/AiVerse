# Shizuku and Plugin Providers

Shizuku runs Android system commands and needs a plugin-level grant of its own; plugin providers connect OpenAI-compatible services and register into model settings once the plugin is enabled. The two are independent and used as needed.

## Shizuku

### Declaration and authorization

Fill in a `purpose` under `contributes.shizuku`; field limits are in the [manifest reference](/en/advanced/plugin-manifest#shizuku). A declaration never grants permission by itself; execution requires:

- the Shizuku service running;
- the app holding Shizuku's system authorization;
- the user enabling the Shizuku grant for this plugin on its detail page.

Once granted, the plugin runs Shizuku commands directly without per-command confirmation. The purpose text does not restrict which commands run, so only grant it to trusted plugins.

### Running commands

From a page:

```ts
const result = await aicode.shizuku.exec('settings get global airplane_mode_on', {timeout: 30});
```

From the process:

```ts
import { hostCall } from '@jieapi/plugin-sdk';

const result = await hostCall('host.shizuku.exec', {
  command: 'settings get global airplane_mode_on',
  timeout: 30
});
```

`timeout` is in seconds and defaults to 120. Commands run on the Android system and their output and exit code come back as host results; a missing grant or stopped service fails and is logged. Overlay page restrictions are in [system overlays](/en/advanced/plugin-overlay#overlay-pages).

## Plugin providers

Register OpenAI-compatible services under `contributes.providers`; field and endpoint limits are in the [manifest reference](/en/advanced/plugin-manifest#providers). The host reuses its existing OpenAI adapter, and the plugin must keep the service reachable.

`baseUrl` may point at a fixed external service or at `http://127.0.0.1:<port>` inside the container.

### How it takes effect

After the plugin is enabled, the host creates an ordinary entry marked "plugin" in **Settings → Providers**:

- users may rename it, change endpoint and credentials, enable or disable it;
- models can be fetched from the compatible service's `/v1/models` and selected;
- while the service is not ready, requests fail outright with no fallback;
- disabling or uninstalling the plugin deletes its entry.

Never embed upstream secrets in the manifest. Credentials belong either to the user in the provider entry or to the plugin in encrypted storage.

### Models and credentials maintained by the plugin

Pages and processes may only maintain providers this plugin declared and that are registered; `contributes.modelAccess` is not required.

| Page call | Process call | Effect |
| --- | --- | --- |
| `aicode.providers.listModels(providerId)` | `host.providers.listModels({providerId})` | Reads configuration, returns `{providerId, models, selectedModel}` without touching upstream |
| `aicode.providers.addModel(providerId, model, options?)` | `host.providers.addModel({providerId, model, contextTokens?})` | Appends a model; duplicates count as success, and the model is auto-selected when none is selected |
| `aicode.providers.deleteModel(providerId, model)` | `host.providers.deleteModel({providerId, model})` | Returns `{providerId, model, models, selectedModel, removed}`; `removed: false` when missing, and deleting the selected model falls back to the remaining ones |
| `aicode.providers.setModelContext(providerId, model, contextTokens)` | `host.providers.setModelContext({providerId, model, contextTokens})` | Writes the model context window |
| `aicode.providers.setApiKey(providerId, apiKey)` | `host.providers.setApiKey({providerId, apiKey})` | Sets a single key; an empty string clears it and values are never echoed back |

After the service starts, sync configuration from the page:

```ts
await aicode.providers.addModel('gateway', 'local-model', {contextTokens: 32768});
const token = (await aicode.secrets.get('gateway-token')).value;
await aicode.providers.setApiKey('gateway', token);
const {models, selectedModel} = await aicode.providers.listModels('gateway');
```

In the process, call the matching `host.providers.*` through the SDK with all arguments in one object:

```ts
await hostCall('host.providers.addModel', {
  providerId: 'gateway',
  model: 'local-model',
  contextTokens: 32768
});
```

Limits and behavior:

- `providerId` accepts the manifest's local ID or the full ID from `model.listProviders()`; other plugins' or user-created entries return `PROVIDER_NOT_FOUND`.
- `contextTokens` is a positive integer from 1 to 10000000 and takes effect on the context budget immediately; supply an accurate value when auto-detection cannot find the window.
- Each provider holds at most 500 models with names up to 200 characters.
- `setApiKey` is encrypted at rest by the host; when the user enabled multi-key mode, the multi-key list still wins over a single key, so the user should either turn multi-key off or maintain that list.

### Starting the service

Plugins start their own local compatible service; the host never launches it. To start with the app, use `runtime.resident: true` with the `app.started` hook, declared per [resident and auto start](/en/advanced/plugin-tools-runtime#resident-and-auto-start).

The hook should return as soon as initialization finishes while the service keeps running in the process. For immediate use after install, provide a manual start action too; the service address must match `baseUrl` and be reachable from the app.
