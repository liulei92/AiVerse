import DefaultTheme from 'vitepress/theme'
import MarkdownActions from './components/MarkdownActions.vue'
import TranslationBanner from './components/TranslationBanner.vue'
import BilibiliEmbed from './components/BilibiliEmbed.vue'
import { installSidebarMemory, restoreAfterRouteChange } from './sidebar-memory'
import { h } from 'vue'
import type { App } from 'vue'

type Router = { onAfterRouteChanged?: (to: string) => void }

export default {
  extends: DefaultTheme,
  Layout() {
    return h(DefaultTheme.Layout, null, {
      'home-hero-before': () => h(TranslationBanner),
      'aside-outline-before': () => h(MarkdownActions, { mode: 'aside' }),
      'doc-before': () => [h(TranslationBanner), h(MarkdownActions, { mode: 'doc' })]
    })
  },
  enhanceApp({ app, router }: { app: App; router?: Router }) {
    app.component('BilibiliEmbed', BilibiliEmbed)

    // 只在浏览器端跑：记住侧边栏分组的展开/收起状态，路由切换后回填
    if (typeof window !== 'undefined' && router) {
      installSidebarMemory()
      const previous = router.onAfterRouteChanged
      router.onAfterRouteChanged = (to: string) => {
        previous?.(to)
        restoreAfterRouteChange()
      }
    }
  }
}
