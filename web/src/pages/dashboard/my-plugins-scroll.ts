/**
 * 「我的插件」列表的滚动记忆。
 *
 * 与 `my-skills-scroll.ts` 同形（进详情前记下离开时的偏移，回来时按同一条 key 取一次），
 * 但槽位独立：两个列表各自持有一份，互不覆盖。
 */
let savedPosition: { key: string; top: number } | undefined

export function rememberMyPluginsScroll(key: string, top: number) {
  savedPosition = { key, top }
}

export function readMyPluginsScroll(key: string): number | undefined {
  return savedPosition?.key === key ? savedPosition.top : undefined
}

export function takeMyPluginsScroll(key: string): number | undefined {
  if (savedPosition?.key !== key) return undefined
  const top = savedPosition.top
  savedPosition = undefined
  return top
}
