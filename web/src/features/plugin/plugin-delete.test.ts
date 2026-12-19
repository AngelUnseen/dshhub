import { beforeEach, describe, expect, it, vi } from 'vitest'

const fetchJson = vi.hoisted(() => vi.fn().mockResolvedValue(null))
const getCsrfHeaders = vi.hoisted(() => vi.fn(() => ({ 'X-XSRF-TOKEN': 'token' })))
vi.mock('@/api/client', () => ({ fetchJson, getCsrfHeaders, WEB_API_PREFIX: '/api/web' }))

const { canDeletePluginVersion, deletePlugin, deletePluginVersion } = await import('./plugin-delete')

describe('plugin delete transport', () => {
  beforeEach(() => {
    fetchJson.mockClear()
  })

  it('deletes a plugin through the portal endpoint with the namespace prefix stripped', async () => {
    await deletePlugin('@global', 'demo')

    expect(fetchJson).toHaveBeenCalledWith('/api/web/plugins/global/demo', expect.objectContaining({ method: 'DELETE' }))
    expect(getCsrfHeaders).toHaveBeenCalled()
  })

  it('deletes a single version', async () => {
    await deletePluginVersion('team', 'demo', '0.2.0')

    expect(fetchJson).toHaveBeenCalledWith(
      '/api/web/plugins/team/demo/versions/0.2.0',
      expect.objectContaining({ method: 'DELETE' }),
    )
  })

  it('only allows deleting versions that are not published or under review', () => {
    // 与技能侧 canDeleteVersion 同一组状态：已上架/审核中必须先撤下再删。
    expect(['DRAFT', 'REJECTED', 'SCAN_FAILED', 'UPLOADED'].every(status => canDeletePluginVersion(status))).toBe(true)
    expect(['PUBLISHED', 'PENDING_REVIEW', 'YANKED', 'SCANNING', null, undefined]
      .some(status => canDeletePluginVersion(status))).toBe(false)
  })
})
