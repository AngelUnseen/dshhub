/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import type { ReactNode } from 'react'
import { createInstance } from 'i18next'
import { I18nextProvider } from 'react-i18next'
import en from '@/i18n/locales/en.json'
import { PluginGovernanceControl, PluginLifecycleControl, PluginVersionYankButton } from './plugin-governance-control'

const copy = en.plugin.governance

async function mount(node: ReactNode) {
  const i18n = createInstance()
  await i18n.init({ lng: 'en', fallbackLng: false, resources: { en: { translation: en } } })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(<I18nextProvider i18n={i18n}><QueryClientProvider client={client}>{node}</QueryClientProvider></I18nextProvider>)
}

function buttons() {
  return screen.queryAllByRole('button').map(button => button.textContent)
}

describe('plugin governance split', () => {
  afterEach(cleanup)

  it('gives the owner archive and unarchive, and nothing else', async () => {
    await mount(<PluginLifecycleControl namespace="team" slug="demo" name="demo" status="ACTIVE" canManage hasPublishedVersion />)
    expect(buttons()).toEqual([copy.ARCHIVE])
  })

  it('swaps archive for unarchive once the plugin is archived', async () => {
    await mount(<PluginLifecycleControl namespace="team" slug="demo" name="demo" status="ARCHIVED" canManage hasPublishedVersion={false} />)
    expect(buttons()).toEqual([copy.UNARCHIVE])
  })

  it('hides archive while there is nothing published, and always offers unarchive', async () => {
    // 技能侧同一口径：没有可下架的公开版本时归档按钮不渲染（skill-detail.tsx / my-skills.tsx 同一条判定）。
    await mount(<PluginLifecycleControl namespace="team" slug="demo" name="demo" status="ACTIVE" canManage hasPublishedVersion={false} />)
    expect(buttons()).toEqual([])
    cleanup()
    // 归档后恢复不看版本：已归档的容器必须能救回来。
    await mount(<PluginLifecycleControl namespace="team" slug="demo" name="demo" status="ARCHIVED" canManage hasPublishedVersion />)
    expect(buttons()).toEqual([copy.UNARCHIVE])
  })

  it('renders no lifecycle action without the manage capability', async () => {
    await mount(<PluginLifecycleControl namespace="team" slug="demo" name="demo" status="ACTIVE" canManage={false} hasPublishedVersion />)
    expect(buttons()).toEqual([])
  })

  it('keeps hide and restore on the governance side, driven by the hidden flag', async () => {
    await mount(<PluginGovernanceControl pluginId={7} namespace="team" slug="demo" name="demo" status="ACTIVE" canGovern />)
    expect(buttons()).toEqual([copy.HIDE])
    cleanup()
    await mount(<PluginGovernanceControl pluginId={7} namespace="team" slug="demo" name="demo" status="ACTIVE" hidden canGovern />)
    expect(buttons()).toEqual([copy.RESTORE])
  })

  it('drops governance actions for archived plugins and for non-governors', async () => {
    await mount(<PluginGovernanceControl pluginId={7} namespace="team" slug="demo" name="demo" status="ARCHIVED" canGovern />)
    expect(buttons()).toEqual([])
    cleanup()
    await mount(<PluginGovernanceControl pluginId={7} namespace="team" slug="demo" name="demo" status="ACTIVE" canGovern={false} />)
    expect(buttons()).toEqual([])
  })

  it('keeps every action button at the default control size', async () => {
    // 技能详情页侧栏的生命周期 / 治理按钮都是默认尺寸（skill-detail.tsx 不传 size）。
    // 这里写死 size="sm" 会让插件页同一张卡里的按钮比技能页矮一档，也与并排的「彻底删除」不齐。
    await mount(<PluginGovernanceControl pluginId={7} namespace="team" slug="demo" name="demo" status="ACTIVE" canGovern />)
    expect(screen.getByRole('button', { name: copy.HIDE }).className).not.toContain('control-sm-height')
    cleanup()
    await mount(<PluginLifecycleControl namespace="team" slug="demo" name="demo" status="ACTIVE" canManage hasPublishedVersion />)
    expect(screen.getByRole('button', { name: copy.ARCHIVE }).className).not.toContain('control-sm-height')
    cleanup()
    await mount(<PluginVersionYankButton namespace="team" slug="demo" version="1.0.0" onSuccess={() => {}} />)
    expect(screen.getByRole('button', { name: en.detail.yankVersion }).className).not.toContain('control-sm-height')
  })
})
