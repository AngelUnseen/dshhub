import { Link } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { buttonVariants } from '@/shared/ui/button'

/**
 * 插件提交入口。与技能市场一致：入口只由「是否登录」决定，页面层负责这一判断；
 * 这里不查询任何能力表，也不置灰——能否真正发布由服务端在提交时判定。
 */
export function PluginSubmitButton({ namespace }: { namespace?: string }) {
  const { t } = useTranslation()
  return (
    <Link className={buttonVariants()} to="/dashboard/plugins/submit" search={{ namespace }}>
      {t('plugin.submit.title')}
    </Link>
  )
}
