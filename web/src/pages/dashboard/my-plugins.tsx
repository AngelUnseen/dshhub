import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, useNavigate, useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import type { components, paths } from '@/api/generated/schema'
import { fetchJson, WEB_API_PREFIX } from '@/api/client'
import { useAuth } from '@/features/auth/use-auth'
import { pluginPublishHintKey, resolvePluginError } from '@/features/plugin/plugin-error-codes'
import { PluginGovernanceControl, PluginLifecycleControl } from '@/features/plugin/plugin-governance-control'
import { pluginLifecycle } from '@/features/plugin/plugin-page-display'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import {
  describePublishRetryError,
  retryPluginPublish,
  type PluginDashboardItemWithPublish,
} from '@/features/plugin/plugin-publish'
import { Search } from 'lucide-react'
import { DashboardPageHeader } from '@/shared/components/dashboard-page-header'
import { EmptyState } from '@/shared/components/empty-state'
import { Pagination } from '@/shared/components/pagination'
import { Input } from '@/shared/ui/input'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { Button } from '@/shared/ui/button'
import { useMyNamespaces } from '@/shared/hooks/use-namespace-queries'
import { useEffect, useState } from 'react'
import { getMySkillFilters, type MySkillFilter } from './my-skill-filters'
import styles from './my-skills.module.css'

type MyPluginQuery = NonNullable<paths['/api/web/me/plugins']['get']['parameters']['query']>

const PAGE_SIZE = 10
const ALL_NAMESPACES = '__all_namespaces__'
/** 加载态骨架行数与「我的技能」一致，保证两页首次进入的视觉节奏相同。 */
const SKELETON_ROWS = 3

export function MyPluginsPage() {
  const { t } = useTranslation()
  const { user } = useAuth()
  const namespaces = useMyNamespaces()
  const queryClient = useQueryClient()
  const navigate = useNavigate({ from: '/dashboard/plugins' })
  const search = useSearch({ from: '/dashboard/plugins' })
  const { page = 0, q = '', namespace } = search
  const [keywordInput, setKeywordInput] = useState(q)
  useEffect(() => setKeywordInput(q), [q])

  const updateSearch = (next: Partial<typeof search>) => {
    void navigate({ search: previous => ({ ...previous, page: undefined, ...next }) })
  }
  const clearFilters = () => {
    setKeywordInput('')
    updateSearch({ q: undefined, namespace: undefined, filter: undefined })
  }
  const superAdmin = user?.platformRoles?.includes('SUPER_ADMIN') ?? false
  // 状态筛选与「我的技能」共用同一份选项与顺序：超管看待治理视图（已发布/已隐藏/已归档），
  // 普通作者看待审核/已发布/已拒绝/已归档。URL 里残留当前角色不可用的筛选退化为「全部」。
  const availableFilters = getMySkillFilters(superAdmin)
  const filter: MySkillFilter = availableFilters.find(value => value === search.filter) ?? 'ALL'
  const hasActiveSearch = Boolean(q || namespace)
  const hasFilters = hasActiveSearch || filter !== 'ALL'
  const query: MyPluginQuery = {
    page,
    size: PAGE_SIZE,
    filter: filter === 'ALL' ? undefined : filter,
    q: q || undefined,
    namespace,
  }
  const plugins = useQuery({
    queryKey: ['plugins', 'owned', user?.userId, query],
    queryFn: ({ signal }) => {
      const params = new URLSearchParams({ page: String(query.page), size: String(query.size) })
      if (query.filter) params.set('filter', query.filter)
      if (query.q) params.set('q', query.q)
      if (query.namespace) params.set('namespace', query.namespace)
      return fetchJson<components['schemas']['PageResponsePluginSummaryResponse']>(
        `${WEB_API_PREFIX}/me/plugins?${params}`, { signal },
      )
    },
  })
  const items = plugins.data?.items ?? []
  const total = plugins.data?.total ?? 0
  const totalPages = Math.max(1, Math.ceil(total / (plugins.data?.size || PAGE_SIZE)))

  useEffect(() => {
    if (plugins.isSuccess && page >= totalPages) {
      void navigate({ search: previous => ({ ...previous, page: totalPages > 1 ? totalPages - 1 : undefined }), replace: true })
    }
  }, [navigate, page, plugins.isSuccess, totalPages])

  // 手动重试发布（design §5.2）：成功后重拉「我的插件」；失败按错误码取文案，不解析 message。
  const retryPublish = useMutation({
    mutationFn: (item: PluginDashboardItemWithPublish) =>
      retryPluginPublish(item.namespace ?? '', item.slug ?? '', item.awaitingPublishVersion ?? ''),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['plugins', 'owned', user?.userId] }),
  })
  // 每行独立的失败文案：mutation 只有一个，但失败原因因插件而异。
  const [retryError, setRetryError] = useState<{ key: string; message: string } | null>(null)

  const startRetry = (item: PluginDashboardItemWithPublish) => {
    setRetryError(null)
    retryPublish.mutate(item, {
      onError: (error) => {
        const descriptor = describePublishRetryError(error)
        setRetryError({ key: `${item.namespace}/${item.slug}`, message: t(descriptor.i18nKey) })
      },
    })
  }

  return (
    <section className={`${styles.page} space-y-5 animate-fade-up`}>
      <DashboardPageHeader
        title={t('plugin.pages.mine')}
        subtitle={t('plugin.pages.mineDescription')}
        actions={<PluginSubmitButton labelKey="plugin.pages.publishNew" withIcon size="sm" className={styles.publishButton} />}
      />
      <section aria-label={t('plugin.pages.filterLabel')} className={`${styles.filterPanel} border border-border/60`}>
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center">
          <form className="flex min-w-0 flex-1 gap-2" onSubmit={event => {
            event.preventDefault()
            updateSearch({ q: keywordInput.trim() || undefined })
          }}>
            <div className="relative min-w-0 flex-1">
              <Search aria-hidden="true" className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
              <Input
                type="search"
                value={keywordInput}
                onChange={event => setKeywordInput(event.target.value)}
                placeholder={t('plugin.visibility.namespaceList.keyword')}
                aria-label={t('plugin.visibility.namespaceList.keyword')}
                className={`${styles.filterControl} bg-background pl-9`}
              />
            </div>
            <Button type="submit" variant="outline" className={styles.filterControl}>{t('nav.search')}</Button>
          </form>
          {/* 与「我的技能」同形：平台治理的 HIDDEN 视图跨所有空间，不再给命名空间筛选。 */}
          {filter === 'HIDDEN' ? null : (
          <Select value={namespace ?? ALL_NAMESPACES} onValueChange={value =>
            updateSearch({ namespace: value === ALL_NAMESPACES ? undefined : value })
          }>
            <SelectTrigger aria-label={t('mySkills.namespaceFilterLabel')} className={`${styles.filterControl} bg-background sm:w-60 sm:shrink-0`}>
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              <SelectItem value={ALL_NAMESPACES}>{t('mySkills.namespaceFilterAll')}</SelectItem>
              {namespace && !namespaces.data?.some(space => space.slug === namespace) && (
                <SelectItem value={namespace}>@{namespace}</SelectItem>
              )}
              {namespaces.data?.map(space => (
                <SelectItem key={space.id} value={space.slug}>@{space.slug}</SelectItem>
              ))}
            </SelectContent>
          </Select>
          )}
        </div>
        <div className="mt-4 flex flex-wrap items-center justify-between gap-3">
          <div role="group" aria-label={t('mySkills.statusFilterLabel')} className="flex flex-wrap gap-2">
            {availableFilters.map(value => (
              <Button
                key={value}
                type="button"
                size="sm"
                className={styles.filterButton}
                variant={filter === value ? 'default' : 'outline'}
                aria-pressed={filter === value}
                onClick={() => updateSearch({ filter: value === 'ALL' ? undefined : value })}
              >
                {t(`mySkills.filters.${value}`)}
              </Button>
            ))}
          </div>
          <div className={`${styles.resultCount} flex items-center text-muted-foreground`}>
            {plugins.data && <span aria-live="polite" aria-atomic="true">{t('plugin.pages.resultCount', { count: total })}</span>}
            {hasFilters && (
              <Button type="button" size="sm" variant="ghost" className={styles.clearButton} onClick={clearFilters}>
                {t('plugin.visibility.namespaceList.clearFilters')}
              </Button>
            )}
          </div>
        </div>
      </section>
      {plugins.isPending && (
        // 与「我的技能」同形骨架屏：加载中占位三行等高卡片，避免列表高度从 0 跳变。
        <div className="grid gap-3" role="status" aria-label={t('common.loading')}>
          {Array.from({ length: SKELETON_ROWS }).map((_, index) => (
            <div key={index} className="h-24 animate-shimmer rounded-xl" />
          ))}
        </div>
      )}
      {plugins.isError && <div role="alert">
        {t('plugin.labels.marketFailed')}{' '}
        <Button size="sm" variant="outline" onClick={() => void plugins.refetch()}>{t('plugin.labels.retry')}</Button>
      </div>}
      {plugins.isSuccess && !items.length && (
        // 与「我的技能」同形：有关键词/命名空间时给「未找到匹配」+ 清除入口；
        // 只有状态筛选时按筛选说「当前筛选下没有插件」；什么都没筛时才是「还没有插件」。
        <EmptyState
          title={hasActiveSearch
            ? t('plugin.pages.mineEmptySearchTitle')
            : filter === 'ALL'
              ? t('plugin.pages.mineEmpty')
              : t('plugin.pages.mineEmptyFilteredTitle')}
          description={hasActiveSearch
            ? t('plugin.pages.mineEmptySearchDescription')
            : filter === 'ALL'
              ? t('plugin.pages.mineEmptyDescription')
              : t(`plugin.pages.mineEmptyFilteredDescription.${filter}`)}
          // 只有状态筛选时不给清除入口：与「我的技能」空态一致，清筛选回到筛选面板上的按钮。
          action={hasActiveSearch
            ? <Button type="button" size="lg" variant="outline" onClick={clearFilters}>{t('plugin.visibility.namespaceList.clearFilters')}</Button>
            : undefined}
        />
      )}
      {items.length > 0 && (
      <ul className="grid gap-3">
        {items.map(item => {
          // 展示态由 status + hidden + 是否有已上架版本派生，与后端 isListed() 同口径。
          const lifecycle = pluginLifecycle(item)
          const hidden = lifecycle === 'HIDDEN'
          // 与技能侧同源：作者被移出 TEAM 空间后只剩查看与安装，管理入口整块不渲染。
          const ownerReadOnly = item.managementState?.ownerReadOnly === true
          return item.namespace && item.slug && (
          <li key={`${item.namespace}/${item.slug}`} className="space-y-3 rounded-xl border bg-card p-4 sm:px-5">
            <div className="flex flex-wrap items-start justify-between gap-3">
              <div className="min-w-0 flex-1 basis-48">
                <div className="flex flex-wrap items-center gap-2">
                  {/* 已上架 / 未上架都进详情页：未上架走同一个路由，由后端按作者身份返回 OWNER_PREVIEW（草稿态）。 */}
                  <Link className="break-all font-medium hover:underline" to="/plugins/$namespace/$slug" params={{ namespace: item.namespace, slug: item.slug }}>
                    {item.packageName ?? item.slug}
                  </Link>
                  <span className="badge-soft bg-muted text-foreground">
                    {t(lifecycle === 'PUBLISHED' && item.statusKey
                      ? item.statusKey : `plugin.visibility.namespaceList.status.${lifecycle}`)}
                  </span>
                </div>
                <p className="mt-1 break-words text-sm text-muted-foreground">
                  @{item.namespace} · {item.publishedVersion?.version ?? '—'} · {t('plugin.pages.copies', { count: item.promptCopyCount ?? 0 })}
                </p>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                {item.status && !ownerReadOnly && (
                  <>
                    <PluginLifecycleControl namespace={item.namespace} slug={item.slug}
                      name={item.packageName ?? item.slug} status={item.status} canManage />
                    <PluginGovernanceControl pluginId={item.id} namespace={item.namespace} slug={item.slug}
                      name={item.packageName ?? item.slug} status={item.status} hidden={hidden}
                      canGovern={superAdmin} />
                  </>
                )}
              </div>
            </div>
            {lifecycle === 'PUBLISHED' && item.noticeKey && <p className="text-sm text-muted-foreground">{t(item.noticeKey)}</p>}
            {ownerReadOnly && <p role="status" className="text-sm text-muted-foreground">{t('plugin.detail.ownerReadOnly')}</p>}
            {!hidden && item.awaitingPublishVersion && (
              <div className="w-full rounded-md border border-border bg-muted/40 px-3 py-2 text-sm">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  {/* 作者可见的等待面（design §4.6 附表）：阶段 + 版本；非成员永远看不到这里。 */}
                  <span className="text-muted-foreground">
                    {t('plugin.review.awaitingPublish')} · {item.awaitingPublishVersion}
                  </span>
                  {!ownerReadOnly && (
                    <Button
                      size="sm"
                      variant="outline"
                      disabled={retryPublish.isPending}
                      onClick={() => startRetry(item)}
                    >
                      {t('plugin.review.publishRetry')}
                    </Button>
                  )}
                </div>
                {/* 脱敏原因：publishError 是稳定错误码，文案一律经 plugin-error-codes 的映射表。 */}
                {item.publishError && (
                  <div className="mt-1 text-muted-foreground">
                    <p>
                      {t('plugin.review.awaitingPublishReason', {
                        reason: t(resolvePluginError(item.publishError).i18nKey),
                      })}
                    </p>
                    {/* 有下一步动作的失败（版本冲突）补一句指引，与技能侧发布页的
                        「标题 + 说明」两行结构一致；无指引的失败只留上面一行。 */}
                    {pluginPublishHintKey(item.publishError) && (
                      <p className="mt-0.5">
                        {t(pluginPublishHintKey(item.publishError) as string)}
                      </p>
                    )}
                  </div>
                )}
                {retryError?.key === `${item.namespace}/${item.slug}` && (
                  <p role="alert" className="mt-1 text-destructive">{retryError.message}</p>
                )}
              </div>
            )}
          </li>
          )
        })}
      </ul>
      )}
      {plugins.data && totalPages > 1 && (
        <Pagination page={Math.min(page, totalPages - 1)} totalPages={totalPages}
          onPageChange={next => updateSearch({ page: next || undefined })} mobileCompact />
      )}
    </section>
  )
}
