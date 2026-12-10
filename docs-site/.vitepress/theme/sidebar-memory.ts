/**
 * 侧边栏分组折叠状态的本地记忆。
 *
 * VitePress 1.6 的 `collapsed` 只是 VPSidebarItem 组件里的一个 ref：
 * 路由切换或整页刷新后组件重建，会回到 config 里写的初始值。这里用 localStorage
 * 记住每个分组上次是展开还是收起，并在页面加载 / 路由切换后回填。
 *
 * 三条约定：
 * - 分组标题作为 key，作用域按路径第一段（文档目录）区分，中英文各自记忆；
 * - 含当前页的分组由 VitePress 强制展开（`.has-active`），这里既不回填也不记录，
 *   避免把强制展开误存成用户偏好；
 * - 首次渲染时脚本可能早于 Vue 水合，点击箭头无效，所以回填要带校验和重试。
 */

const STORAGE_KEY = 'aicode:sidebar-groups:v1'
const RETRY_INTERVAL_MS = 100
const MAX_RETRIES = 60

/** 分组标题 -> 是否折叠 */
type GroupState = Record<string, boolean>
/** 作用域（如 `/advanced`、`/en/advanced`）-> 分组状态 */
type Store = Record<string, GroupState>

function readStore(): Store {
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY)
    if (!raw) return {}
    const parsed: unknown = JSON.parse(raw)
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {}
    return parsed as Store
  } catch {
    return {}
  }
}

function writeStore(store: Store): void {
  try {
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(store))
  } catch {
    // 无痕模式或配额用尽时静默失败，不影响页面功能
  }
}

/** 当前页所属的侧边栏作用域：`/advanced/...` -> `/advanced`，`/en/advanced/...` -> `/en/advanced`。 */
function currentScope(): string {
  const parts = window.location.pathname.split('/').filter(Boolean)
  if (parts[0] === 'en') return parts[1] ? `/en/${parts[1]}` : '/en'
  return parts[0] ? `/${parts[0]}` : '/'
}

function groups(): HTMLElement[] {
  return Array.from(
    document.querySelectorAll<HTMLElement>('.VPSidebar .VPSidebarItem.collapsible')
  )
}

/** 分组标题取 `.item` 下第一个 `.text` 的文字；取不到返回 null。 */
function groupTitle(item: HTMLElement): string | null {
  const text = item.querySelector<HTMLElement>(':scope > .item .text')
  const title = text?.textContent?.trim()
  return title ? title : null
}

/** 是否由 VitePress 因「含当前页」强制展开。 */
function isForcedOpen(item: HTMLElement): boolean {
  return item.classList.contains('has-active')
}

let applying = false

/**
 * 回填一次。
 * 返回 true 表示还需要重试（分组还没渲染出来，或者点击没生效）。
 */
function applyOnce(): boolean {
  const list = groups()
  if (list.length === 0) return true

  const saved = readStore()[currentScope()]
  if (!saved) return false

  let retry = false
  applying = true
  try {
    for (const item of list) {
      const title = groupTitle(item)
      if (!title || !(title in saved)) continue
      if (isForcedOpen(item)) continue
      const want = saved[title]
      if (item.classList.contains('collapsed') === want) continue

      const trigger =
        item.querySelector<HTMLElement>(':scope > .item .caret') ??
        item.querySelector<HTMLElement>(':scope > .item')
      trigger?.click()

      // 未水合时点击无效；DOM 更新也可能是下个 tick，交给下一轮校验
      if (item.classList.contains('collapsed') !== want) retry = true
    }
  } finally {
    applying = false
  }
  return retry
}

/** 把当前分组状态写回记忆；只写与本作用域已存值不同的项。 */
function captureCurrent(): void {
  const list = groups()
  if (list.length === 0) return

  const store = readStore()
  const scope = currentScope()
  const next: GroupState = { ...(store[scope] ?? {}) }
  let changed = false

  for (const item of list) {
    const title = groupTitle(item)
    if (!title) continue
    if (isForcedOpen(item)) continue
    const collapsed = item.classList.contains('collapsed')
    if (next[title] !== collapsed) {
      next[title] = collapsed
      changed = true
    }
  }

  if (!changed) return
  store[scope] = next
  writeStore(store)
}

function applyWithRetry(attempt = 0): void {
  const needRetry = applyOnce()
  if (!needRetry || attempt >= MAX_RETRIES) return
  window.setTimeout(() => applyWithRetry(attempt + 1), RETRY_INTERVAL_MS)
}

/** 挂载监听；重复调用无副作用。 */
export function installSidebarMemory(): void {
  if (typeof window === 'undefined') return

  // 点击侧边栏任意位置后记录最新状态（分组标题和箭头都会切换折叠）
  document.addEventListener(
    'click',
    (event) => {
      if (applying) return
      const target = event.target as HTMLElement | null
      if (!target?.closest('.VPSidebar')) return
      window.setTimeout(captureCurrent, 0)
    },
    true
  )

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => applyWithRetry())
  } else {
    applyWithRetry()
  }
}

/** 路由切换后回填（由主题 enhanceApp 的 router 钩子调用）。 */
export function restoreAfterRouteChange(): void {
  applyWithRetry()
}
