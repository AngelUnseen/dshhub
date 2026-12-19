import { beforeEach, describe, expect, it, vi } from 'vitest'

const fetchJson = vi.hoisted(() => vi.fn().mockResolvedValue(null))
const getCsrfHeaders = vi.hoisted(() => vi.fn(() => ({ 'X-XSRF-TOKEN': 'token' })))
vi.mock('@/api/client', () => ({ fetchJson, getCsrfHeaders, WEB_API_PREFIX: '/api/web' }))

// 错误翻译在 plugin-submission-service 的测试里覆盖；这里只验证「委托给同一张映射表」。
const describeSubmissionError = vi.hoisted(() => vi.fn(() => ({
  errorCode: 'PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED',
  i18nKey: 'plugin.error.previewWarningsUnconfirmed',
  guidance: 'NONE',
  known: true,
  details: { unconfirmed: ['ENTRY_COUNT_LARGE'] },
})))
vi.mock('./plugin-submission-service', () => ({ describeSubmissionError }))

const {
  RERELEASABLE_VERSION_STATUSES,
  canRereleasePluginVersion,
  describeRereleaseError,
  rereleasePluginVersion,
  suggestNextPluginVersion,
} = await import('./plugin-rerelease')

describe('plugin re-release transport', () => {
  beforeEach(() => {
    fetchJson.mockClear()
    getCsrfHeaders.mockClear()
    describeSubmissionError.mockClear()
  })

  it('re-releases a version through the portal endpoint with the namespace prefix stripped', async () => {
    await rereleasePluginVersion('@team', 'demo', '2.0.0', '2.0.1')

    expect(fetchJson).toHaveBeenCalledWith(
      '/api/web/plugins/team/demo/versions/2.0.0/rerelease',
      expect.objectContaining({ method: 'POST' }),
    )
    expect(getCsrfHeaders).toHaveBeenCalledWith({ 'Content-Type': 'application/json' })
  })

  it('serializes the target version and the confirmation flag in the body', async () => {
    await rereleasePluginVersion('team', 'demo', '2.0.0', '2.0.1', true)

    const [, init] = fetchJson.mock.calls[0] as [string, RequestInit]
    expect(JSON.parse(String(init.body))).toEqual({ targetVersion: '2.0.1', confirmWarnings: true })
  })

  it('defaults the confirmation flag to false so the first attempt always asks the server', async () => {
    await rereleasePluginVersion('team', 'demo', '2.0.0', '2.0.1')

    const [, init] = fetchJson.mock.calls[0] as [string, RequestInit]
    expect(JSON.parse(String(init.body))).toEqual({ targetVersion: '2.0.1', confirmWarnings: false })
  })

  it('only offers re-release for published versions that still have a server-side artifact', () => {
    // 与技能侧 canRereleaseVersion 同一集合：只有已上架版本能再上一次架。
    expect([...RERELEASABLE_VERSION_STATUSES]).toEqual(['PUBLISHED'])
    expect(canRereleasePluginVersion({ status: 'PUBLISHED', sourceType: 'npm' })).toBe(true)
    expect(canRereleasePluginVersion({ status: 'PUBLISHED', sourceType: null })).toBe(true)
    // git 版本按仓库地址 + 冻结 commit 分发，平台手里没有可重发的制品。
    expect(canRereleasePluginVersion({ status: 'PUBLISHED', sourceType: 'git' })).toBe(false)
    expect(['DRAFT', 'PENDING_REVIEW', 'YANKED', 'SCANNING', null, undefined]
      .some(status => canRereleasePluginVersion({ status, sourceType: 'npm' }))).toBe(false)
  })

  it('suggests the next patch version, degrading unknown shapes to a trailing .1', () => {
    // 与技能详情页 suggestNextVersion 同一规则。
    expect(suggestNextPluginVersion('1.2.3')).toBe('1.2.4')
    expect(suggestNextPluginVersion('2.0.0')).toBe('2.0.1')
    expect(suggestNextPluginVersion('1.2')).toBe('1.2.1')
    expect(suggestNextPluginVersion('2.0.0-rc.1')).toBe('2.0.0-rc.1.1')
  })

  it('translates failures with the shared submission mapping, including the unconfirmed codes', () => {
    const descriptor = describeRereleaseError(new Error('boom'))

    expect(describeSubmissionError).toHaveBeenCalledTimes(1)
    expect(descriptor.errorCode).toBe('PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED')
    expect(descriptor.details.unconfirmed).toEqual(['ENTRY_COUNT_LARGE'])
  })
})
