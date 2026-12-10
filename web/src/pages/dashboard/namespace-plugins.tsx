import { useEffect, useState } from 'react'
import { useNavigate, useParams } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { ApiError } from '@/api/client'
import { useAuth } from '@/features/auth/use-auth'
import { NamespaceHeader } from '@/features/namespace/namespace-header'
import { NamespaceManagementBack, NamespaceManagementNav } from '@/features/namespace/namespace-management-nav'
import { PluginMarketCard } from '@/features/plugin/plugin-market-card'
import { useNamespacePlugins } from '@/features/plugin/plugin-label-queries'
import { EmptyState } from '@/shared/components/empty-state'
import { Pagination } from '@/shared/components/pagination'
import { SkeletonList } from '@/shared/components/skeleton-loader'
import { toRouterPath } from '@/shared/lib/base-path'
import { useNamespaceDetail } from '@/shared/hooks/use-namespace-queries'

const PAGE_SIZE = 20

/**
 * 命名空间管理 · 插件页签。
 *
 * <p>版式与技能页签（`namespace-management.tsx` + `NamespaceSkills`）保持一致：
 * 返回入口 → 空间信息卡 → 页签 → 「插件列表」标题 → 三列卡片网格 → 分页 → 空态。
 * 页签内不再放发布按钮，也不再提供状态 / 标签筛选与行内归档、隐藏操作——
 * 这些属于「我的插件」的管理视图，空间页签只做浏览。
 */
export function NamespacePluginsPage() {
  const { slug } = useParams({ from: '/dashboard/namespaces/$slug/plugins' })
  const { data: namespace } = useNamespaceDetail(slug)
  return (
    <div className="space-y-6">
      <NamespaceManagementBack />
      {namespace ? <NamespaceHeader namespace={namespace} /> : null}
      <NamespaceManagementNav slug={slug} active="plugins" />
      <NamespacePlugins key={slug} namespace={slug} />
    </div>
  )
}

function NamespacePlugins({ namespace }: { namespace: string }) {
  const { t, i18n } = useTranslation()
  const navigate = useNavigate()
  const { user } = useAuth()
  const locale = i18n.resolvedLanguage ?? i18n.language
  const [page, setPage] = useState(0)

  // 与技能页签同形：切换命名空间时回到第一页。
  useEffect(() => {
    setPage(0)
  }, [namespace])

  const plugins = useNamespacePlugins({ namespace, page, size: PAGE_SIZE, locale, userId: user?.userId })
  const items = plugins.data?.items ?? []
  const total = plugins.data?.total ?? 0
  const totalPages = Math.max(Math.ceil(total / (plugins.data?.size || PAGE_SIZE)), 1)

  return (
    <div className="space-y-8 animate-fade-up">
      <div className="space-y-6">
        <h2 className="text-2xl font-bold font-heading">{t('plugin.pages.list')}</h2>
        {plugins.isPending ? (
          <SkeletonList count={6} />
        ) : plugins.isError ? (
          <p role="alert">
            {t(plugins.error instanceof ApiError && plugins.error.status === 403
              ? 'plugin.pages.spaceUnavailable' : 'plugin.labels.marketFailed')}
          </p>
        ) : items.length ? (
          <>
            <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-5">
              {items.map((item, idx) => {
                if (!item.namespace || !item.slug) return null
                const itemNamespace = item.namespace
                const itemSlug = item.slug
                return (
                  <div key={`${itemNamespace}/${itemSlug}`} className={`relative animate-fade-up delay-${Math.min(idx + 1, 6)}`}>
                    <PluginMarketCard
                      item={item}
                      returnTo={toRouterPath(window.location.pathname, window.location.search)}
                      onOpen={() => void navigate({
                        to: '/plugins/$namespace/$slug',
                        params: { namespace: itemNamespace, slug: itemSlug },
                        search: { returnTo: toRouterPath(window.location.pathname, window.location.search) },
                      })}
                    />
                  </div>
                )
              })}
            </div>
            {total > PAGE_SIZE ? (
              <Pagination page={page} totalPages={totalPages} onPageChange={setPage} />
            ) : null}
          </>
        ) : (
          <EmptyState
            title={t('plugin.visibility.namespaceList.empty')}
            description={t('plugin.pages.namespaceEmptyDescription')}
          />
        )}
      </div>
    </div>
  )
}
