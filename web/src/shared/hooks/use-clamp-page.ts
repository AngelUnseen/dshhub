import { useEffect } from 'react'

/**
 * 页码越界回落（页码统一 0-based）。
 *
 * URL 里的 `page` 是唯一事实来源，所以「当前页已经不存在」只能由数据反过来纠正：
 * 归档 / 隐藏 / 删除最后一条后 total 变小，URL 仍停在一个空页上，
 * 页面就会显示「共 N 个」却配一个空列表。两页必须同源处理，否则同一个操作在
 * 「我的技能」停在空列表、在「我的插件」自动跳回最后一页。
 *
 * 返回 null 表示当前页有效；否则返回回落目标（`undefined` = 回到第一页）。
 */
export function clampOverflowPage(
  page: number,
  totalPages: number,
): { page: number | undefined } | null {
  if (page < totalPages) return null
  return { page: totalPages > 1 ? totalPages - 1 : undefined }
}

interface UseClampOverflowPageOptions {
  page: number
  totalPages: number
  /** 只有拿到与本页匹配的数据、且不在请求中时才纠正，避免用上一页的 total 误判。 */
  ready: boolean
  onOverflow: (page: number | undefined) => void
}

export function useClampOverflowPage({ page, totalPages, ready, onOverflow }: UseClampOverflowPageOptions) {
  useEffect(() => {
    if (!ready) return
    const target = clampOverflowPage(page, totalPages)
    if (!target) return
    onOverflow(target.page)
  }, [onOverflow, page, ready, totalPages])
}
