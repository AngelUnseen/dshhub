import { useNavigate, useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import { SkillsPage } from './skills'
import { SuitesPage } from './suites'

/**
 * 技能市场页：把「技能」与「套件」两个目录收在同一个页面下。
 *
 * Tab 状态放进地址栏（`/skills?tab=suites`），直链、刷新和分享落到同一视图；
 * SkillHub 是默认视图，地址里不出现 `tab` 参数，历史 `/skills` 链接保持原样。
 */
export function SkillsMarketPage() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const search = useSearch({ from: '/skills' })
  const activeTab = search.tab === 'suites' ? 'suites' : 'skillhub'

  return (
    <Tabs
      value={activeTab}
      onValueChange={(value) => navigate({
        to: '/skills',
        // 保留关键词/标签等筛选，切回 SkillHub 时沿用用户已经输入的条件。
        search: {
          q: search.q,
          namespace: search.namespace,
          label: search.label,
          sort: search.sort,
          page: search.page,
          starredOnly: search.starredOnly,
          tab: value === 'suites' ? 'suites' : undefined,
        },
        replace: true,
      })}
      className="space-y-4 sm:space-y-6"
    >
      <div className="-m-1 overflow-x-auto p-1">
        {/* 与命名空间管理页的导航一致：下划线横条铺满整行，Tab 自带左右留白、彼此紧挨。 */}
        <TabsList className="!flex !w-full !gap-1">
          <TabsTrigger data-analytics-id="market.skillhub.tab" value="skillhub" className="shrink-0 px-4">{t('market.tabs.skillHub')}</TabsTrigger>
          <TabsTrigger data-analytics-id="market.suites.tab" value="suites" className="shrink-0 px-4">{t('market.tabs.suites')}</TabsTrigger>
        </TabsList>
      </div>
      <TabsContent value="skillhub"><SkillsPage /></TabsContent>
      <TabsContent value="suites"><SuitesPage /></TabsContent>
    </Tabs>
  )
}
