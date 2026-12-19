import { Plus } from 'lucide-react'
import { Link } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { buttonVariants, type ButtonProps } from '@/shared/ui/button'

/**
 * 插件发布入口。与技能市场一致：入口只由「是否登录」决定，页面层负责这一判断；
 * 这里不查询任何能力表，也不置灰——能否真正发布由服务端在提交时判定。
 *
 * <p>市场页的按钮文案与技能市场的发布入口同源（`nav.publish`）：用户侧只说"发布"，
 * 不在入口上暴露"提交/审核"这类内部处理。控制台「我的插件」页头改用
 * `plugin.pages.publishNew`（与「我的技能」页的"发布新技能"同形），由调用方显式传入。
 */
export function PluginSubmitButton({ namespace, labelKey = 'nav.publish', withIcon = false, size, className }: {
  namespace?: string
  labelKey?: string
  withIcon?: boolean
  /** 与同页其他主按钮对齐时显式指定（默认沿用全局按钮尺寸）。 */
  size?: ButtonProps['size']
  /** 页头主按钮沿用页面级密度（「我的技能」的发布的同款）。 */
  className?: string
}) {
  const { t } = useTranslation()
  return (
    <Link className={buttonVariants({ size, className })} to="/dashboard/plugins/publish" search={{ namespace }}>
      {withIcon ? <Plus aria-hidden="true" className="h-4 w-4" /> : null}
      {t(labelKey)}
    </Link>
  )
}
