# System Overlays

A system overlay is a host-managed Android floating window whose page is still HTML from the plugin package. It suits desktop pets, status HUDs and background approval panels, anything that must appear outside the app.

## Declaration

Use `contributes.overlay` to declare the purpose and surface; fields, size ranges and count limits are in the [manifest reference](/en/advanced/plugin/manifest#overlay). At most 8 plugin overlay windows may exist at once, windows cannot go fullscreen and are not guaranteed to cover secure screens.

## Authorization

A declaration never creates a window by itself; both conditions below must hold:

1. The user enables the overlay grant for this plugin on its detail page;
2. The app holds the system "display over other apps" permission.

When either is missing, `overlay.create` returns `OVERLAY_NOT_AUTHORIZED` or `OVERLAY_SYSTEM_PERMISSION_MISSING`. Disabling, uninstalling or revoking the grant makes the host close the windows that plugin created.

## Create and update

Ordinary pages create a declared surface with `aicode.overlay.create({surface?, width?, height?, visibilityPolicy?})`:

```js
const overlay = await aicode.overlay.create({
  surface: 'pet',
  width: 120,
  height: 120,
  visibilityPolicy: 'always'
});
```

It returns `OverlayInfo` with `overlayId`, `pluginId`, size, position, dragging, snapping and visibility policy. Width and height are dp, while `x` / `y` of the create result are screen pixels without `density` or `foreground`. Omitted sizes fall back to manifest defaults; values outside 48–720 × 48–1200 return `PARAM_INVALID`.

Update:

```js
await aicode.overlay.update(overlay.overlayId, {
  width: 160,
  height: 160,
  visible: true,
  visibilityPolicy: 'foreground',
  dx: 12,
  dy: -8
});
```

Close:

```js
await aicode.overlay.close(overlay.overlayId);
// inside the overlay page the id may be omitted to close itself
await aicode.overlay.close();
```

Overlay pages read `OverlaySelfInfo` via `self()`, which additionally carries `density` and `foreground`, with `x` / `y` as the current position in dp:

```js
const self = await aicode.overlay.self();
// { overlayId, pluginId, width, height, x, y, density, draggable, snap, visibilityPolicy, foreground }
```

Window position is saved per `pluginId:surfaceId` and restored on restart or auto-launch. Dragging the window or calling `moveBy` updates the saved position.

## Process interface

Processes call through the SDK's `hostCall`:

| Method | Parameters | Effect |
| --- | --- | --- |
| `host.overlay.create` | `{surface?, width?, height?, visibilityPolicy?}` | Returns `{overlayId, width, height, ...}` |
| `host.overlay.update` | `{overlayId, width?, height?, visible?, visibilityPolicy?, dx?, dy?}` | Updates the window |
| `host.overlay.close` | `{overlayId}` or `{surface}` | Closes the window |
| `host.overlay.postMessage` | `{overlayId?, surface?, payload}` | Posts a message to the overlay page |

## Overlay pages

Overlays also work best with Vue + TypeScript; the HTML shell and build steps are in [page build](/en/advanced/plugin/source-build#page-build). An overlay's `context()` returns `AicodeOverlayContext` with only plugin and window identity, page ID, version and density, no workspace or file interfaces of ordinary pages; delegate file or command work to the plugin process over messages.

Transparent background and interaction go in the `.vue` file:

```vue
<template>
  <button class="ball" @click="sendClick">{{ label }}</button>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue';

const label = ref('AI');
const off = aicode.overlay.onMessage((message) => {
  if (message.type === 'state') label.value = message.busy ? 'Busy' : 'AI';
});

onMounted(async () => {
  const rect = document.body.getBoundingClientRect();
  await aicode.overlay.setDragRegion({left: 0, top: 0, width: rect.width, height: rect.height});
});
onUnmounted(off);

async function sendClick(): Promise<void> {
  await aicode.overlay.postMessage({type: 'click'});
}
</script>

<style>
html, body, #app {
  margin: 0;
  width: 100%;
  height: 100%;
  overflow: hidden;
  background: transparent;
}
.ball {
  width: 100%;
  height: 100%;
  border: 0;
  border-radius: 50%;
  background: var(--aicode-primary);
  color: var(--aicode-on-surface);
}
</style>
```

Overlay pages support these operations:

- `overlay.self()` reads own id, size, position and density;
- `overlay.setDragRegion(rect)` declares regions where the host takes over dragging, in CSS pixels;
- `overlay.resize(width, height, options?)` resizes the own window, in dp;
- `overlay.setVisibilityPolicy(policy)` sets when the window shows;
- `overlay.moveBy(dx, dy)` requests a move;
- `overlay.onMessage(handler)` receives `state`, `resize`, `appState`, `click`, `dragStart`, `dragEnd`, `longPress` and `snap`;
- `overlay.postMessage(payload)` sends interaction back to the plugin process `overlay.message` handler.

Overlay pages must not call Shizuku, shell or the terminal. When those are needed, the overlay posts a request to the plugin process and lets it execute.

## Edge snapping

`surface.snap` declares the snap axis after a drag is released:

| Value | Behavior |
| --- | --- |
| `none` | No snapping, the release position stands, default |
| `x` | Snap to the left or right edge |
| `y` | Snap to the top or bottom edge |
| `both` | Snap to the nearest edge within 40dp |

Snapping only triggers when a window edge is within 40dp of a screen edge; releasing in the middle keeps the window in place without auto-docking. The host does the work: it picks the nearest edge within 40dp, animates the move over 280ms and stores the final position. Plugins never compute window geometry and never need to know the screen size.

When snapping starts the page receives:

```js
{type: 'snap', edge: 'left' | 'right' | 'top' | 'bottom', x, y}
```

`x`/`y` are the target position in dp, consistent with `self()`. Pages switch their docked look by `edge`, for example flipping direction, lying down or drawing only into the docked half. The host only guarantees the window touches the screen edge and never lets it leave the screen.

`dragEnd` `x`/`y` are dp too, consistent with `snap` and `self()`; after a drag starts the window is not yet snapped, so listen for `dragStart` to restore the undocked form.

```js
let edge = null;

aicode.overlay.onMessage((message) => {
  if (message.type === 'snap') {
    edge = message.edge;
    document.body.dataset.edge = edge;
  } else if (message.type === 'dragStart') {
    edge = null;
    delete document.body.dataset.edge;
  }
});
```

Calling `overlay.resize` while docked keeps the window on the same edge; an explicit `options.x` or `options.y` takes precedence.

## Resize animation

`overlay.resize` applies immediately without `options`; with `{animate: true}` the host transitions size and position inside the existing window over 280ms without reloading the page.

```js
await aicode.overlay.resize(320, 480, {animate: true, x: 40, y: 120});
```

- `options.x/y` are the target position in the same dp unit as `self()`;
- the host clamps the target window into the screen;
- when the transition finishes the page receives `{type: "resize", width, height, x, y}` with the final dp position;
- a returned promise does not mean the animation has finished;
- the system window only relays out at the start and end of the transition, moving through content clipping and translation in between; Android 14 and later disables the extra system position transition;
- pages should use fixed content sizes with clipping and fading instead of re-laying out during the animation;
- a new resize request continues from the current state, and closing the window stops the animation.

## Visibility policy

`visibilityPolicy` is up to the plugin; the host imposes no business rule:

| Value | Behavior |
| --- | --- |
| `always` | Always visible |
| `foreground` | Only while the app is in the foreground |
| `background` | Only while the app is in the background |

Foreground state follows `ProcessLifecycleOwner`. Plugins may also poll `aicode.app.isForeground()` or `host.app.isForeground` in the process.

## Auto start

A plugin can read its own settings in the `app.started` hook and then call `host.overlay.create`. Hook and resident configuration are in [resident and auto start](/en/advanced/plugin/tools-runtime#resident-and-auto-start); an example handler:

```ts
import { definePlugin, hostCall } from '@jieapi/plugin-sdk';

definePlugin({
  handlers: {
    'hooks.boot': async () => {
      const enabled = await hostCall<{content: string}>('host.fs.read', {path: 'data://enabled'})
        .then((result) => result.content.trim() === 'true')
        .catch(() => false);
      if (!enabled) return {logs: ['overlay disabled']};
      await hostCall('host.overlay.create', {
        surface: 'ball',
        visibilityPolicy: 'always'
      });
      return {logs: ['overlay created']};
    }
  }
});
```

The host only dispatches the event at app start; whether to create, at what size and how many are all the plugin's call. When the overlay grant is off or the system permission is missing, creation fails and is logged.

## Reference source

The repository `plugins/samples/` directory ships working overlay examples to compare against, such as `background-approval`.
