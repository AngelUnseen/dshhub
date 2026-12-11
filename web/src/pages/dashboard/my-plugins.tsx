import { useMutation, useQuery, useQueryClient, keepPreviousData } from '@tanstack/react-query'
import { useNavigate, useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import type { components, paths } from '@/api/generated/schema'
import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import { useAuth } from '@/features/auth/use-auth'
import { pluginPublishHintKey, resolvePluginError } from '@/features/plugin/plugin-error-codes'
import { PluginManageMenuItems } from '@/features/plugin/plugin-governance-control'
import {
  getPluginHeadlineVersion,
  getPluginOwnerPreviewVersion,
  getPluginPublishedVersion,
  hasPluginPendingPreview,
  pluginAvatarPath,
  pluginStatusLabelKey,
} from '@/features/plugin/plugin-page-display'
import { PluginSubmitButton } from '@/features/plugin/plugin-submit-button'
import { PluginVisibilityDialog } from '@/features/plugin/plugin-visibility-dialog'
import {
  describePublishRetryError,
  retryPluginPublish,
  type PluginDashboardItemWithPublish,
} from '@/features/plugin/plugin-publish'
import { SkillAvatar } from '@/features/skill/skill-avatar'
import { Copy, Eye, Globe, Info, LockKeyhole, MoreHorizontal, Package, Search, Upload, Undo2, Users } from 'lucide-react'
import { formatCompactCount } from '@/shared/lib/number-format'
import { lifecycleTone } from '@/shared/lib/lifecycle-status'
import { pluginIndexStatus, pluginIndexStatusKey } from '@/shared/lib/plugin-index-status'
import { toRouterPath, withBasePath } from '@/shared/lib/base-path'
import { copyToClipboard } from '@/shared/lib/clipboard'
import { toast } from '@/shared/lib/toast'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { DashboardItemCard, DashboardItemMeta } from '@/shared/components/dashboard-item-card'
import { DashboardPageHeader } from '@/shared/components/dashboard-page-header'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle, DialogTrigger } from '@/shared/ui/dialog'
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger } from '@/shared/ui/dropdown-menu'
import { EmptyState } from '@/shared/components/empty-state'
import { Pagination } from '@/shared/components/pagination'
import { StatusPill } from '@/shared/components/status-pill'
import { Input } from '@/shared/ui/input'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { Button } from '@/shared/ui/button'
import { useMyNamespaces } from '@/shared/hooks/use-namespace-queries'
import { useClampOverflowPage } from '@/shared/hooks/use-clamp-page'
import { useCallback, useEffect, useState } from 'react'
import { getMySkillFilters, type MySkillFilter } from './my-skill-filters'
import styles from './my-skills.module.css'

type MyPluginQuery = NonNullable<paths['/api/web/me/plugins']['get']['parameters']['query']>
type PluginSummary = components['schemas']['PluginSummaryResponse']

const PAGE_SIZE = 10
const ALL_NAMESPACES = '__all_namespaces__'
/** 加载态骨架行数与「我的技能」一致，保证两页首次进入的视觉节奏相同。 */
const SKELETON_ROWS = 3

/** 让 Radix 先关菜单再跑路由跳转，否则关闭时会抢回焦点。与「我的技能」同一处理。 */
function deferMenuNavigation(action: () => void) {
  setTimeout(action, 0)
}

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
    // 与「我的技能」同口径：翻页时保留上一页数据，不闪骨架屏。
    placeholderData: keepPreviousData,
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

  // 与「我的技能」同一套越界回落：拿到本页数据后若页码已不存在，退回最后一页。
  const fallBackToLastPage = useCallback((next: number | undefined) => {
    void navigate({ search: previous => ({ ...previous, page: next }), replace: true })
  }, [navigate])
  useClampOverflowPage({
    page,
    totalPages,
    ready: plugins.isSuccess && !plugins.isFetching,
    onOverflow: fallBackToLastPage,
  })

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

  // 撤回待审版本：与技能侧同名动作同义，插件端点是 /versions/{version}/withdraw-review。
  const [withdrawTarget, setWithdrawTarget] = useState<{ namespace: string; slug: string; version: string; name: string } | null>(null)
  const withdrawReview = useMutation({
    mutationFn: (target: { namespace: string; slug: string; version: string }) =>
      fetchJson<void>(
        `${WEB_API_PREFIX}/plugins/${encodeURIComponent(target.namespace)}/${encodeURIComponent(target.slug)}`
        + `/versions/${encodeURIComponent(target.version)}/withdraw-review`,
        { method: 'POST', headers: getCsrfHeaders() },
      ),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['plugins', 'owned', user?.userId] }),
  })

  // 可见性弹窗：与技能侧同一交互，受「有已上架版本 + 未归档 + 无待审更新」门槛约束。
  const [visibilityTarget, setVisibilityTarget] = useState<{ namespace: string; slug: string; visibility: string } | null>(null)

  const openDetail = (item: PluginSummary) => {
    if (!item.namespace || !item.slug) return
    void navigate({
      to: '/plugins/$namespace/$slug',
      params: { namespace: item.namespace, slug: item.slug },
      search: { returnTo: toRouterPath(window.location.pathname, window.location.search) },
    })
  }

  /** 「更新」= 发布新版本：插件没有技能那种 updateSkill 深链，只需带上命名空间。 */
  const handleUpdate = (item: PluginSummary) => {
    if (!item.namespace) return
    void navigate({ to: '/dashboard/plugins/publish', search: { namespace: item.namespace } })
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
          <form data-analytics-id="plugin.owned.search" className="flex min-w-0 flex-1 gap-2" onSubmit={event => {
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
            <SelectTrigger data-analytics-id="plugin.owned.namespace.interact" aria-label={t('mySkills.namespaceFilterLabel')} className={`${styles.filterControl} bg-background sm:w-60 sm:shrink-0`}>
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              <SelectItem data-analytics-id="plugin.owned.namespace" value={ALL_NAMESPACES}>{t('mySkills.namespaceFilterAll')}</SelectItem>
              {namespace && !namespaces.data?.some(space => space.slug === namespace) && (
                <SelectItem data-analytics-id="plugin.owned.namespace" value={namespace}>@{namespace}</SelectItem>
              )}
              {namespaces.data?.map(space => (
                <SelectItem data-analytics-id="plugin.owned.namespace" key={space.id} value={space.slug}>@{space.slug}</SelectItem>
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
                data-analytics-id="plugin.owned.filter"
                type="button"
                size="sm"
                className={styles.filterButton}
                variant={filter === value ? 'default' : 'outline'}
                aria-pressed={filter === value}
                onClick={() => updateSearch({ filter: value === 'ALL' ? undefined : value })}
              >
                {t(`plugin.owned.filters.${value}`)}
              </Button>
            ))}
          </div>
          <div className={`${styles.resultCount} flex items-center text-muted-foreground`}>
            {plugins.data && <span aria-live="polite" aria-atomic="true">{t('plugin.pages.resultCount', { count: total })}</span>}
            {hasFilters && (
              <Button data-analytics-id="plugin.owned.clear" type="button" size="sm" variant="ghost" className={styles.clearButton} onClick={clearFilters}>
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
          const hidden = item.hidden === true
          const archived = item.status === 'ARCHIVED'
          // 与技能侧同一套三件套：头条版本 = 已上架版本，无上架时是在途版本。
          const headline = getPluginHeadlineVersion(item)
          const published = getPluginPublishedVersion(item)
          const preview = getPluginOwnerPreviewVersion(item)
          // 与技能侧同源：作者被移出 TEAM 空间后只剩查看与安装，管理入口整块不渲染。
          const ownerReadOnly = item.managementState?.ownerReadOnly === true
          const writable = !hidden && !ownerReadOnly
          const title = item.displayName ?? item.packageName ?? item.slug ?? ''
          // 徽标口径与技能侧逐档对齐：隐藏 / 归档 / 版本状态，全部走同一张映射表。
          // 版本三件套缺失时（旧响应或仅下发 awaiting 字段）按「发布中 / 发布失败」兜底，
          // 不把在途状态误报成「未上架」。
          const badgeStatus = hidden ? 'HIDDEN'
            : archived ? 'ARCHIVED'
              : headline?.status ?? published?.status
                ?? (item.publishError ? 'PUBLISH_FAILED' : item.awaitingPublishVersion ? 'PUBLISHING' : null)
          const badgeKey = pluginStatusLabelKey(badgeStatus, Boolean(published))
          // 已上架时优先用可见性策略给出的 statusKey：它会带上空间可见范围的差异说明，
          // 与市场卡片同一句话（技能侧列表同理）。
          const badgeLabel = !hidden && !archived && badgeStatus === 'PUBLISHED' && item.statusKey
            ? t(item.statusKey) : t(badgeKey)
          // 已隐藏 / 已归档由治理动作决定，市场是否收录已不是作者能改的事；此时不显示索引状态，
          // 否则「已隐藏」旁边挂一个「已收录」会自相矛盾。
          const indexStatus = hidden || archived ? null : pluginIndexStatus(item)
          const hasPendingPreview = hasPluginPendingPreview(item)
          const canChangeVisibility = writable && !archived && Boolean(published) && !hasPendingPreview
          const versionLabel = preview && published && preview.version !== published.version
            ? t('mySkills.versionDifference', { version: preview.version, published: published.version })
            : headline?.version ? `v${headline.version}` : '—'
          const visibilityLabel = t(`publish.visibilityOptions.${item.visibility === 'PRIVATE' ? 'private' : item.visibility === 'NAMESPACE_ONLY' ? 'namespaceOnly' : 'public'}`)
          const coordinate = `@${item.namespace}/${item.slug}`
          const detailSearch = new URLSearchParams({ returnTo: toRouterPath(window.location.pathname, window.location.search) })
          return item.namespace && item.slug && (
          <li key={`${item.namespace}/${item.slug}`}>
            <DashboardItemCard
              dense
              interactive={!hidden}
              analyticsId={hidden ? undefined : 'plugin.owned.open'}
              onClick={hidden ? undefined : () => openDetail(item)}
              className="relative border-border/70 hover:shadow-none"
              avatar={<SkillAvatar name={title} url={pluginAvatarPath(item.avatarUrl)} seed={`${item.namespace}/${item.slug}`} size="h-8 w-8 text-xs" />}
              titleText={title}
              title={hidden ? title : <a href={withBasePath(`/plugins/${item.namespace}/${encodeURIComponent(item.slug)}?${detailSearch}`)}
                className="block truncate rounded-sm hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                onClick={event => {
                  event.stopPropagation()
                  if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
                  event.preventDefault()
                  openDetail(item)
                }}>{title}</a>}
              status={<StatusPill tone={lifecycleTone(badgeStatus)} className="shrink-0">{badgeLabel}</StatusPill>}
              actions={item.status && !ownerReadOnly ? <>
                {writable && !archived && <Button data-analytics-id="plugin.owned.update.open" size="sm" variant="outline"
                  className={`${styles.updateButton} ${styles.desktopUpdate}`} onClick={event => {
                    event.stopPropagation()
                    handleUpdate(item)
                  }}><Upload aria-hidden="true" className="h-4 w-4" />{t('mySkills.update')}</Button>}
                {/* Keep the menu nonmodal so a new Dialog owns the focus trap during the handoff. */}
                <DropdownMenu modal={false}>
                  <DropdownMenuTrigger asChild>
                    <Button size="icon" variant="outline" className={styles.moreButton}
                      title={t('mySkills.moreActions')} aria-label={t('mySkills.moreActionsFor', { skill: title })}
                      onClick={event => event.stopPropagation()}>
                      <MoreHorizontal aria-hidden="true" className="h-4 w-4" />
                    </Button>
                  </DropdownMenuTrigger>
                  <DropdownMenuContent align="end" className={styles.moreMenu} onClick={event => event.stopPropagation()}>
                    {!hidden && <DropdownMenuItem onSelect={() => deferMenuNavigation(() => openDetail(item))}>
                      <Eye aria-hidden="true" className="mr-2 h-4 w-4" />{t('mySkills.viewDetail')}
                    </DropdownMenuItem>}
                    <DropdownMenuItem onSelect={async () => {
                      try { await copyToClipboard(coordinate); toast.success(t('plugin.owned.coordinateCopied')) }
                      catch { toast.error(t('plugin.owned.coordinateCopyFailed')) }
                    }}><Copy aria-hidden="true" className="mr-2 h-4 w-4" />{t('plugin.owned.copyCoordinate')}</DropdownMenuItem>
                    {writable && !archived && <DropdownMenuItem data-analytics-id="plugin.owned.update.open" className={styles.mobileUpdate}
                      onSelect={() => deferMenuNavigation(() => handleUpdate(item))}>
                      <Upload aria-hidden="true" className="mr-2 h-4 w-4" />{t('mySkills.update')}
                    </DropdownMenuItem>}
                    {canChangeVisibility && <DropdownMenuItem data-analytics-id="plugin.owned.visibility.open"
                      onSelect={() => setVisibilityTarget({ namespace: item.namespace!, slug: item.slug!, visibility: item.visibility ?? 'PUBLIC' })}>
                      <Eye aria-hidden="true" className="mr-2 h-4 w-4" />{t('skillVisibility.title')}
                    </DropdownMenuItem>}
                    {writable && hasPendingPreview && preview?.version && (
                      <DropdownMenuItem data-analytics-id="plugin.owned.review.withdraw"
                        onSelect={() => setWithdrawTarget({ namespace: item.namespace!, slug: item.slug!, version: preview.version!, name: title })}>
                        <Undo2 aria-hidden="true" className="mr-2 h-4 w-4" />{t('mySkills.withdrawReview')}
                      </DropdownMenuItem>
                    )}
                    <DropdownMenuSeparator />
                    <PluginManageMenuItems namespace={item.namespace} slug={item.slug} pluginId={item.id}
                      name={title} status={item.status} hidden={hidden}
                      canManage={writable} canGovern={superAdmin} hasPublishedVersion={Boolean(published)} />
                  </DropdownMenuContent>
                </DropdownMenu>
              </> : undefined}
              summary={item.summary?.trim() ? item.summary : t('mySkills.noSummary')}
              summaryTitle={item.summary?.trim() ? item.summary : undefined}
              meta={<>
                <DashboardItemMeta className={styles.coordinate} title={coordinate}
                  icon={<Package aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />}>{coordinate}</DashboardItemMeta>
                <DashboardItemMeta className={styles.visibility}
                  title={t('skillVisibility.current', { visibility: t(`skillVisibility.${item.visibility ?? 'PUBLIC'}`) })}
                  icon={item.visibility === 'PRIVATE' ? <LockKeyhole aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />
                    : item.visibility === 'NAMESPACE_ONLY' ? <Users aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />
                      : <Globe aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />}>{visibilityLabel}</DashboardItemMeta>
                <span className={`${styles.version} truncate ${preview && published ? styles.pendingVersion : 'font-mono'}`}>{versionLabel}</span>
                <DashboardItemMeta className={styles.downloads} title={t('plugin.pages.copies', { count: item.promptCopyCount ?? 0 })}
                  icon={<Copy aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />}>
                  {formatCompactCount(item.promptCopyCount ?? 0)}
                </DashboardItemMeta>
                {indexStatus && <StatusPill tone={indexStatus === 'listed' ? 'success' : 'warning'}
                  title={t('plugin.visibility.indexStatus.label')}>
                  {t(pluginIndexStatusKey(indexStatus))}
                </StatusPill>}
                {/* Portal overlays also bubble through the card React tree. */}
                <span className="contents" onClick={event => event.stopPropagation()}>
                  <Dialog>
                    <DialogTrigger asChild>
                      <button type="button" className={styles.infoButton} aria-label={t('plugin.owned.metadataDetailsFor', { plugin: title })}>
                        <Info aria-hidden="true" className="h-[13px] w-[13px] shrink-0" />
                        <span className="truncate">{t('plugin.owned.metadataDetails')}</span>
                      </button>
                    </DialogTrigger>
                    <DialogContent>
                      <DialogHeader>
                        <DialogTitle>{t('plugin.owned.metadataDetails')}</DialogTitle>
                        <DialogDescription className="break-words [overflow-wrap:anywhere]">{title}</DialogDescription>
                      </DialogHeader>
                      <div className="space-y-3 text-sm [overflow-wrap:anywhere]">
                        <p className="font-mono">{coordinate}</p>
                        <p>{item.summary?.trim() ? item.summary : t('mySkills.noSummary')}</p>
                        <p>{t('skillVisibility.current', { visibility: t(`skillVisibility.${item.visibility ?? 'PUBLIC'}`) })}</p>
                        <p>{versionLabel}</p>
                        <p>{t('plugin.pages.copies', { count: item.promptCopyCount ?? 0 })}: {item.promptCopyCount ?? 0}</p>
                        {indexStatus && <p>{t(pluginIndexStatusKey(indexStatus))}</p>}
                        {ownerReadOnly && <p role="status">{t('plugin.detail.ownerReadOnly')}</p>}
                      </div>
                    </DialogContent>
                  </Dialog>
                </span>
              </>}
            >
              {noticeText(item, t)}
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
                        data-analytics-id="plugin.owned.review.retry"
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
            </DashboardItemCard>
          </li>
          )
        })}
      </ul>
      )}
      {plugins.data && totalPages > 1 && (
        <Pagination analyticsId="plugin.owned.paginate" page={Math.min(page, totalPages - 1)} totalPages={totalPages}
          onPageChange={next => updateSearch({ page: next || undefined })} mobileCompact />
      )}

      {visibilityTarget && <PluginVisibilityDialog {...visibilityTarget} open hideTrigger
        onOpenChange={open => { if (!open) setVisibilityTarget(null) }} />}

      <ConfirmDialog
        confirmAnalyticsId="plugin.owned.review.withdraw.confirm"
        cancelAnalyticsId="plugin.owned.review.withdraw.cancel"
        open={!!withdrawTarget}
        onOpenChange={open => { if (!open) setWithdrawTarget(null) }}
        title={t('mySkills.withdrawConfirmTitle')}
        description={withdrawTarget ? t('mySkills.withdrawConfirmDescription', { skill: withdrawTarget.name }) : ''}
        confirmText={t('mySkills.withdrawReview')}
        onConfirm={async () => {
          if (!withdrawTarget) return
          try {
            await withdrawReview.mutateAsync(withdrawTarget)
            toast.success(t('mySkills.withdrawSuccessTitle'), t('mySkills.withdrawSuccessDescription', { skill: withdrawTarget.name }))
            setWithdrawTarget(null)
          } catch (error) {
            toast.error(t('mySkills.withdrawErrorTitle'), error instanceof Error ? error.message : '')
            throw error
          }
        }}
      />
    </section>
  )
}

/** 已上架版本的说明句；没有说明句时不占位，避免整行被空白撑高。 */
function noticeText(item: PluginSummary, t: (key: string) => string) {
  if (item.status === 'ARCHIVED' || item.hidden) return null
  return item.noticeKey ? <p className="text-sm text-muted-foreground">{t(item.noticeKey)}</p> : null
}
