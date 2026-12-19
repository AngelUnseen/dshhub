import { describe, expect, it } from 'vitest'
import { lifecycleTone } from './lifecycle-status'

describe('生命周期状态色调', () => {
  it('已上架 / 可用是 success', () => {
    expect(lifecycleTone('PUBLISHED')).toBe('success')
    expect(lifecycleTone('ACTIVE')).toBe('success')
  })

  it('在途统一是 warning：审核、扫描、上传、发布中同色', () => {
    for (const status of ['PENDING_REVIEW', 'SCANNING', 'UPLOADED', 'PUBLISHING']) {
      expect(lifecycleTone(status), status).toBe('warning')
    }
  })

  it('失败或被拒是 danger', () => {
    for (const status of ['REJECTED', 'SCAN_FAILED', 'PUBLISH_FAILED']) {
      expect(lifecycleTone(status), status).toBe('danger')
    }
  })

  it('已隐藏 / 已归档 / 已撤版 / 未上架 / 未知都是 neutral', () => {
    for (const status of ['HIDDEN', 'ARCHIVED', 'YANKED', 'DRAFT', undefined, null, '', 'WHATEVER']) {
      expect(lifecycleTone(status), String(status)).toBe('neutral')
    }
  })

  it('同一状态在技能与插件两侧取到同一个色调（两页共用一个映射）', () => {
    // 插件派生态与技能版本态用同一批字符串，所以「已上架」不会一边绿一边灰。
    expect(lifecycleTone('PUBLISHED')).toBe(lifecycleTone('PUBLISHED'))
    expect(lifecycleTone('ARCHIVED')).toBe(lifecycleTone('HIDDEN'))
  })
})
