/** @vitest-environment jsdom */
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { ReactNode } from 'react'
import type { LabelItem } from '@/api/types'
import { PluginHeaderLabels } from './plugin-label-chips'

vi.mock('@tanstack/react-router', () => ({
  // 只关心跳去哪：把 search 摊成 query，断言目标页与筛选参数。
  Link: ({ to, search, children }: { to: string; search: { q: string; label: string; sort: string; page: number }; children: ReactNode }) =>
    <a href={`${to}?q=${search.q}&label=${search.label}&sort=${search.sort}&page=${search.page}`}>{children}</a>,
}))

const labels: LabelItem[] = [
  { slug: 'verified', type: 'NORMAL', displayName: 'Verified' },
  { slug: 'featured', type: 'PRIVILEGED', displayName: 'Featured' },
] as LabelItem[]

describe('PluginHeaderLabels', () => {
  afterEach(cleanup)

  it('sends label clicks to the plugin market with that label filtered', () => {
    render(<PluginHeaderLabels labels={labels} labelSearch={slug => ({ q: '', label: slug, sort: 'newest', page: 0 })} />)
    // 与技能页跳全局搜索不同：插件标签落在插件市场自己的筛选参数上。
    // 参数集与市场页同形（q / label / sort / page），落地即是一份可分享的筛选结果。
    expect(screen.getByText('Verified').closest('a')?.getAttribute('href')).toBe('/plugins?q=&label=verified&sort=newest&page=0')
    expect(screen.getByText('Featured').closest('a')?.getAttribute('href')).toBe('/plugins?q=&label=featured&sort=newest&page=0')
  })

  it('stays display-only when the caller does not own that route', () => {
    render(<PluginHeaderLabels labels={labels} />)
    expect(screen.queryAllByRole('link')).toHaveLength(0)
    expect(screen.getAllByRole('listitem')).toHaveLength(2)
  })
})
