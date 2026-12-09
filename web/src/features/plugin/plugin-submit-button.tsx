import { Plus } from 'lucide-react'
import { Link } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { buttonVariants } from '@/shared/ui/button'

/**
 * 插件发布入口。与技能市场一致：入口只由「是否登录」决定，页面层负责这一判断；
 * 这里不查询任何能力表，也不置灰——能否真正发布由服务端在提交时判定。
 *
 * <p>市场页的按钮文案与技能市场的发布入口同源（`nav.publish`）：用户侧只说"发布"，
 * 不在入口上暴露"提交/审核"这类内部处理。控制台「我的插件」页头改用
 * `plugin.pages.publishNew`（与「我的技能」页的"发布新技能"同形），由调用方显式传入。
 */
export function PluginSubmitButton({ namespace, labelKey = 'nav.publish', withIcon = false }: {
  namespace?: string
  labelKey?: string
  withIcon?: boolean
}) {
  const { t } = useTranslation()
  return (
    <Link className={buttonVariants()} to="/dashboard/plugins/submit" search={{ namespace }}>
      {withIcon ? <Plus aria-hidden="true" className="h-4 w-4" /> : null}
      {t(labelKey)}
    </Link>
  )
}
