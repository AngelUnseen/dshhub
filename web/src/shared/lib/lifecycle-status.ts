/**
 * 生命周期状态 → 标签色调 的唯一映射。
 *
 * 「我的技能」与「我的插件」共用一份映射：同一个状态（例如待审 / 已上架 / 已归档）在两页
 * 必须是同一个颜色与同一个措辞，否则作者在两个列表里会把同一件事读成两种处境。
 *
 * 色调语义只有四档，新增状态时请归入其中一档，不要为单个状态新造颜色：
 * - `success`：已上架、可用
 * - `warning`：在途（审核 / 扫描 / 上传 / 发布中），需要等待或在别处处理
 * - `danger`：失败或被拒（审核拒绝 / 扫描失败 / 发布失败），需要作者动手
 * - `neutral`：不可见或不生效（已隐藏 / 已归档 / 已撤版 / 未知）
 */
export type StatusTone = 'neutral' | 'success' | 'warning' | 'danger'

const TONE_BY_STATUS: Record<string, StatusTone> = {
  // 已上架
  PUBLISHED: 'success',
  ACTIVE: 'success',
  // 在途
  PENDING: 'warning',
  PENDING_REVIEW: 'warning',
  SCANNING: 'warning',
  SCAN_PASSED: 'warning',
  UPLOADED: 'warning',
  APPROVED: 'warning',
  PUBLISHING: 'warning',
  // 失败
  REJECTED: 'danger',
  SCAN_FAILED: 'danger',
  PUBLISH_FAILED: 'danger',
  FAILED: 'danger',
  // 不生效
  HIDDEN: 'neutral',
  ARCHIVED: 'neutral',
  YANKED: 'neutral',
}

export function lifecycleTone(status?: string | null): StatusTone {
  return (status && TONE_BY_STATUS[status]) || 'neutral'
}
