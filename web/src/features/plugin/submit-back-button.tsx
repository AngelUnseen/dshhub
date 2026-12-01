/**
 * 插件提交页页头返回按钮（design §10.2、S25）。
 *
 * 固定返回「我的插件」`/dashboard/plugins`：不读 `returnTo`、不依赖浏览器历史、
 * 不因来源页不同而改变目标。这是产品裁决 v2.20 ③，v2.19 的 `normalizeSkillDetailReturnTo`
 * 口径对插件提交页作废。
 */

import { ArrowLeft } from 'lucide-react'
import { Link } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { buttonVariants } from '@/shared/ui/button'
import { cn } from '@/shared/lib/utils'

/** 「我的插件」的固定路由；本组件不提供任何可覆盖目标的属性。 */
export const PLUGIN_SUBMIT_BACK_TARGET = '/dashboard/plugins' as const

/** ghost + ArrowLeft 的返回入口；只用路由 Link，不使用 window.history。 */
export function PluginSubmitBackButton() {
  const { t } = useTranslation()

  return (
    <Link
      // 路由由 T09 注册；在此之前用类型断言保留固定目标，不引入任何来源分支。
      to={PLUGIN_SUBMIT_BACK_TARGET as never}
      className={cn(buttonVariants({ variant: 'ghost' }), 'inline-flex items-center gap-2')}
    >
      <ArrowLeft aria-hidden="true" className="h-4 w-4" />
      {t('plugin.submit.back')}
    </Link>
  )
}
