/** @vitest-environment jsdom */
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react'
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

  it('confirms archive with the same copy and non-destructive button as the skill page', async () => {
    // 归档在技能详情页是可撤销的主色确认（skill-detail.tsx / my-skills.tsx / my-plugins.tsx 同一套文案），
    // 插件详情页不能只把插件名丢进弹窗、再用 red 按钮暗示不可逆。
    await mount(<PluginLifecycleControl namespace="team" slug="demo" name="demo-plugin" status="ACTIVE" canManage hasPublishedVersion />)
    fireEvent.click(screen.getByRole('button', { name: copy.ARCHIVE }))
    const dialog = await screen.findByRole('dialog', { name: en.plugin.owned.archiveConfirmTitle })
    expect(dialog.textContent).toContain(en.plugin.owned.archiveConfirmDescription.replace('{{plugin}}', 'demo-plugin'))
    const confirm = within(dialog).getByRole('button', { name: copy.ARCHIVE })
    expect(confirm.className).not.toContain('bg-destructive')
  })

  it('confirms unarchive with the restore copy instead of the bare plugin name', async () => {
    await mount(<PluginLifecycleControl namespace="team" slug="demo" name="demo-plugin" status="ARCHIVED" canManage hasPublishedVersion={false} />)
    fireEvent.click(screen.getByRole('button', { name: copy.UNARCHIVE }))
    const dialog = await screen.findByRole('dialog', { name: en.plugin.owned.unarchiveConfirmTitle })
    expect(dialog.textContent).toContain(en.plugin.owned.unarchiveConfirmDescription.replace('{{plugin}}', 'demo-plugin'))
  })

  it('confirms the platform hide with an impact sentence and keeps it destructive', async () => {
    // 平台下架是裁决动作，红色保留；但说明同样要交代后果，不能只把插件名丢进弹窗。
    await mount(<PluginGovernanceControl pluginId={7} namespace="team" slug="demo" name="demo-plugin" status="ACTIVE" canGovern />)
    fireEvent.click(screen.getByRole('button', { name: copy.HIDE }))
    const dialog = await screen.findByRole('dialog', { name: copy.hideConfirmTitle })
    expect(dialog.textContent).toContain(copy.hideConfirmDescription.replace('{{plugin}}', 'demo-plugin'))
    expect(within(dialog).getByRole('button', { name: copy.HIDE }).className).toContain('bg-destructive')
  })

  it('explains what yanking a version costs instead of showing the bare version number', async () => {
    // 与技能详情页共用同一组 key：同一个动作在两页不能有两套确认文案。
    await mount(<PluginVersionYankButton namespace="team" slug="demo" version="1.4.2" onSuccess={() => {}} />)
    fireEvent.click(screen.getByRole('button', { name: en.detail.yankVersion }))
    const dialog = await screen.findByRole('dialog', { name: en.detail.yankVersionConfirmTitle })
    expect(dialog.textContent).toContain(en.detail.yankVersionConfirmDescription.replace('{{version}}', '1.4.2'))
  })

  it('greys out the yank entry once the version is no longer published', async () => {
    // 撤过 / 未上架的版本再点撤版只会拿到 409；按钮保留占位但必须置灰。
    await mount(<PluginVersionYankButton namespace="team" slug="demo" version="1.4.2" disabled onSuccess={() => {}} />)
    expect(screen.getByRole('button', { name: en.detail.yankVersion }).hasAttribute('disabled')).toBe(true)
    cleanup()
    await mount(<PluginVersionYankButton namespace="team" slug="demo" version="1.4.2" onSuccess={() => {}} />)
    expect(screen.getByRole('button', { name: en.detail.yankVersion }).hasAttribute('disabled')).toBe(false)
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
