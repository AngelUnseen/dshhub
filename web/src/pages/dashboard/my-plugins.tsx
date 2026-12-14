import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useNavigate, useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import type { components } from '@/api/generated/schema'
import { fetchJson, getCsrfHeaders, WEB_API_PREFIX } from '@/api/client'
import { useAuth } from '@/features/auth/use-auth'
import { pluginPublishHintKey, resolvePluginError } from '@/features/plugin/plugin-error-codes'
import { usePluginGovernanceAction } from '@/features/plugin/plugin-governance-control'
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
import { Archive, Copy, Eye, Globe, Info, LockKeyhole, MoreHorizontal, Package, RotateCcw, Search, Upload, Undo2, Users } from 'lucide-react'
import { formatCompactCount } from '@/shared/lib/number-format'
import { lifecycleTone } from '@/shared/lib/lifecycle-status'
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
import { useMyPlugins } from '@/shared/hooks/use-user-queries'
import { useCallback, useEffect, useRef, useState } from 'react'
import { getMyPluginEmptyStateKey, getMyPluginFilters, type MyPluginFilter } from './my-plugin-filters'
import { rememberMyPluginsScroll, readMyPluginsScroll, takeMyPluginsScroll } from './my-plugins-scroll'
import styles from './my-skills.module.css'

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
  /** 与「我的技能」同形的滚动记忆，但用插件侧自己的槽位：进详情再回来时列表停在原处。 */
  const moreTrigger = useRef<HTMLButtonElement | null>(null)
  const searchInput = useRef<HTMLInputElement>(null)
  const restoredTrigger = useRef<HTMLButtonElement | null>(null)

  // 与「我的技能」同口径：筛选/翻页都由调用方显式写 page，不在 updateSearch 里统一清零。
  const updateSearch = useCallback((next: Partial<typeof search>, options?: { replace?: boolean }) => {
    void navigate({ to: '/dashboard/plugins', search: previous => ({ ...previous, ...next }), replace: options?.replace })
  }, [navigate])
  const clearFilters = () => {
    setKeywordInput('')
    updateSearch({ q: undefined, namespace: undefined, filter: undefined, page: 0 })
  }
  const superAdmin = user?.platformRoles?.includes('SUPER_ADMIN') ?? false
  // 状态筛选档位由插件侧自己持有（与技能侧取值相同，但不共用同一份声明）：
  // 超管看待治理视图，普通作者看待审核/已发布/已拒绝/已归档。
  // URL 里残留当前角色不可用的筛选退化为「全部」。
  const availableFilters = getMyPluginFilters(superAdmin)
  const filter: MyPluginFilter = availableFilters.find(value => value === search.filter) ?? 'ALL'
  // 键里用解析后的 filter：URL 残留不可用档位时它退化为 ALL，与真正生效的查询一致。
  const scrollKey = JSON.stringify([user?.userId, q, namespace ?? '', filter, page])
  const emptyStateKey = getMyPluginEmptyStateKey(filter)
  const hasActiveSearch = Boolean(q.trim() || namespace)
  const hasFilters = hasActiveSearch || filter !== 'ALL'
  // 与「我的技能」同一取数入口：参数、保留上一页数据、查询键都收在共享 hook 里。
  const plugins = useMyPlugins({
    page,
    size: PAGE_SIZE,
    filter: filter === 'ALL' ? undefined : filter,
    q: q || undefined,
    namespace,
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

  // 与「我的技能」同形：从详情返回时把列表滚回离开前的偏移（插件侧独立记录）。
  useEffect(() => {
    if (plugins.isPending) return
    const top = readMyPluginsScroll(scrollKey)
    if (top === undefined) return
    const frame = requestAnimationFrame(() => {
      takeMyPluginsScroll(scrollKey)
      window.scrollTo({ top, behavior: 'instant' })
    })
    return () => cancelAnimationFrame(frame)
  }, [plugins.isPending, scrollKey])

  // 手动重试发布（design §5.2）：成功后重拉「我的插件」；失败按错误码取文案，不解析 message。
  const retryPublish = useMutation({
    mutationFn: (item: PluginDashboardItemWithPublish) =>
      retryPluginPublish(item.namespace ?? '', item.slug ?? '', item.awaitingPublishVersion ?? ''),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['plugins', 'owned'] }),
  })
  // 每行独立的失败文案：mutation 只有一个，但失败原因因插件而异。
  const [retryError, setRetryError] = useState<{ key: string; message: string } | null>(null)

  const startRetry = (item: PluginDashboardItemWithPublish) => {
    setRetryError(null)
    retryPublish.mutate(item, {
      onError: (error) => {
        const descriptor = describePublishRetryError(error)
        // 重试失败的下一步取决于失败原因（冲突 / 产物缺失 / 上游 5xx），
        // 没有稳定码时至少把服务端原文给出来，否则只剩一句「操作未完成」。
        setRetryError({
          key: `${item.namespace}/${item.slug}`,
          message: descriptor.upstreamMessage || t(descriptor.i18nKey),
        })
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
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['plugins', 'owned'] }),
  })

  // 归档 / 取消归档 / 恢复隐藏：与技能侧同一套页面级确认弹窗，菜单项只负责选出目标行。
  const governance = usePluginGovernanceAction()
  const [archiveTarget, setArchiveTarget] = useState<{ namespace: string; slug: string; name: string } | null>(null)
  const [unarchiveTarget, setUnarchiveTarget] = useState<{ namespace: string; slug: string; name: string } | null>(null)
  const [restoreHiddenTarget, setRestoreHiddenTarget] = useState<{ namespace: string; slug: string; pluginId: number; name: string } | null>(null)
  // 技能侧同一条门槛：只有超管在「已隐藏」视图里才看得到恢复动作。
  const canRestoreHidden = superAdmin && filter === 'HIDDEN'

  const handleArchive = async () => {
    if (!archiveTarget) return
    try {
      await governance.mutateAsync({ action: 'ARCHIVE', namespace: archiveTarget.namespace, slug: archiveTarget.slug })
      toast.success(t('plugin.owned.archiveSuccessTitle'), t('plugin.owned.archiveSuccessDescription', { plugin: archiveTarget.name }))
      setArchiveTarget(null)
    } catch (error) {
      toast.error(t('plugin.owned.archiveErrorTitle'), error instanceof Error ? error.message : '')
      throw error
    }
  }

  const handleUnarchive = async () => {
    if (!unarchiveTarget) return
    try {
      await governance.mutateAsync({ action: 'UNARCHIVE', namespace: unarchiveTarget.namespace, slug: unarchiveTarget.slug })
      toast.success(t('plugin.owned.unarchiveSuccessTitle'), t('plugin.owned.unarchiveSuccessDescription', { plugin: unarchiveTarget.name }))
      setUnarchiveTarget(null)
    } catch (error) {
      toast.error(t('plugin.owned.unarchiveErrorTitle'), error instanceof Error ? error.message : '')
      throw error
    }
  }

  const handleRestoreHidden = async () => {
    if (!restoreHiddenTarget) return
    try {
      await governance.mutateAsync({ action: 'RESTORE', namespace: restoreHiddenTarget.namespace, slug: restoreHiddenTarget.slug, pluginId: restoreHiddenTarget.pluginId })
      toast.success(t('plugin.owned.restoreHiddenSuccessTitle'), t('plugin.owned.restoreHiddenSuccessDescription', { plugin: restoreHiddenTarget.name }))
      setRestoreHiddenTarget(null)
    } catch (error) {
      toast.error(t('plugin.owned.restoreHiddenErrorTitle'), error instanceof Error ? error.message : '')
      throw error
    }
  }

  // 可见性弹窗：与技能侧同一交互，受「有已上架版本 + 未归档 + 无待审更新」门槛约束。
  const [visibilityTarget, setVisibilityTarget] = useState<{ namespace: string; slug: string; visibility: string } | null>(null)

  const openDetail = (item: PluginSummary) => {
    if (!item.namespace || !item.slug) return
    rememberMyPluginsScroll(scrollKey, window.scrollY)
    void navigate({
      to: '/plugins/$namespace/$slug',
      params: { namespace: item.namespace, slug: item.slug },
      search: { returnTo: toRouterPath(window.location.pathname, window.location.search) },
    })
  }

  // 与「我的技能」同形：确认弹窗关闭后把焦点还给⋯按钮；行已被刷新移除时退回搜索框。
  const restoreMoreFocus = (event: Event) => {
    event.preventDefault()
    const trigger = moreTrigger.current
    if (trigger?.isConnected) {
      restoredTrigger.current = trigger
      trigger.focus()
    } else {
      restoredTrigger.current = null
      searchInput.current?.focus()
    }
  }

  // Query invalidation can remove the row after its confirmation has already closed.
  useEffect(() => {
    const trigger = restoredTrigger.current
    if (!trigger) return
    const active = document.activeElement
    if (!trigger.isConnected) {
      if (active === document.body) searchInput.current?.focus()
      restoredTrigger.current = null
    } else if (active !== trigger && active !== document.body) {
      restoredTrigger.current = null
    }
  }, [plugins.data?.items])

  /**
   * 「更新」= 发布新版本。深链参数与技能侧 `updateSkill` / `updateName` / `visibility` 同形：
   * 插件侧没有元数据单改端点，包来源仍必填，但发布页据此进入「更新插件」模式，
   * 命名空间与可见范围沿用当前插件（可见范围只在更新版本时才能放宽，见 PRD §6.3）。
   */
  const handleUpdate = (item: PluginSummary, title: string) => {
    if (!item.namespace || !item.slug) return
    void navigate({
      to: '/dashboard/plugins/publish',
      search: {
        namespace: item.namespace,
        updatePlugin: item.slug,
        updateName: title,
        visibility: item.visibility ?? 'PUBLIC',
      },
    })
  }

  // 与「我的技能」同形：首屏失败 / 加载都整页替换（页头与筛选面板不先渲染出来）。
  if (plugins.isError && !plugins.data) {
    return (
      <div className="space-y-3" role="alert">
        <p className="text-sm text-muted-foreground">{t('plugin.labels.marketFailed')}</p>
        <Button size="sm" variant="outline" onClick={() => void plugins.refetch()}>{t('plugin.labels.retry')}</Button>
      </div>
    )
  }

  if (plugins.isPending) {
    return (
      <div className="space-y-4 animate-fade-up">
        {Array.from({ length: SKELETON_ROWS }).map((_, index) => (
          <div key={index} className="h-24 animate-shimmer rounded-xl" />
        ))}
      </div>
    )
  }

  return (
    <div className={`${styles.page} animate-fade-up`}>
      <DashboardPageHeader
        title={t('plugin.pages.mine')}
        subtitle={t('plugin.pages.mineDescription')}
        actions={<PluginSubmitButton labelKey="plugin.pages.publishNew" withIcon size="sm" className={styles.publishButton} />}
      />
      <section aria-label={t('plugin.pages.filterLabel')} className={`${styles.filterPanel} border border-border/60`}>
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center">
          <form data-analytics-id="plugin.owned.search" className="flex min-w-0 flex-1 gap-2" onSubmit={event => {
            event.preventDefault()
            updateSearch({ q: keywordInput.trim() || undefined, page: 0 }, { replace: true })
          }}>
            <div className="relative min-w-0 flex-1">
              <Search aria-hidden="true" className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-muted-foreground" />
              <Input
                ref={searchInput}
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
            updateSearch({ namespace: value === ALL_NAMESPACES ? undefined : value, page: 0 })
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
                onClick={() => updateSearch({ filter: value === 'ALL' ? undefined : value, page: 0 })}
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
      {plugins.data && total === 0 && (
        // 与「我的技能」同形：有关键词/命名空间时给「未找到匹配」+ 清除入口；
        // 其余情况按筛选查表取词（ALL → 还没有插件，其他档 → 当前筛选下没有插件）。
        <EmptyState
          title={hasActiveSearch ? t('myPlugins.emptySearchTitle') : t(emptyStateKey.title)}
          description={hasActiveSearch ? t('myPlugins.emptySearchDescription') : t(emptyStateKey.description)}
          // 只有状态筛选时不给清除入口：与「我的技能」空态一致，清筛选回到筛选面板上的按钮。
          action={hasActiveSearch
            ? <Button data-analytics-id="plugin.owned.clear" type="button" size="lg" variant="outline" onClick={clearFilters}>{t('plugin.visibility.namespaceList.clearFilters')}</Button>
            : undefined}
        />
      )}
      {plugins.data && total > 0 && (
      // 与「我的技能」同形：共用 styles.skillList 的 20px 上边距与 16px 行间距，容器结构也一致（div + grid）。
      <div className={`${styles.skillList} grid grid-cols-1 gap-3`}>
        {items.map(item => {
          // 与技能侧同源：是否处于「已隐藏」视图由当前筛选决定，而不是行上的 hidden 字段。
          const hidden = filter === 'HIDDEN'
          const archived = item.status === 'ARCHIVED'
          // 与技能侧同一套三件套：头条版本 = 已上架版本，无上架时是在途版本。
          const headline = getPluginHeadlineVersion(item)
          const published = getPluginPublishedVersion(item)
          // 与技能侧逐条照抄：只有「比已上架更新的在途版本」才算预览，被撤下的不算。
          const ownerPreviewVersion = getPluginOwnerPreviewVersion(item)
          const preview = ownerPreviewVersion && ownerPreviewVersion.id !== published?.id && ownerPreviewVersion.status !== 'YANKED'
            ? ownerPreviewVersion : null
          // 与技能侧同源：作者被移出 TEAM 空间后只剩查看与安装，管理入口整块不渲染。
          const ownerReadOnly = item.managementState?.ownerReadOnly === true
          const writable = !hidden && !ownerReadOnly
          // 标题与简介优先读在途版本（技能侧同口径），没有在途版本才回落到已上架 / slug
          // （不回落到 npm 包名：站内身份统一是 `@ns/slug`，包名只在安装区出现）。
          const displayName = preview?.displayName ?? item.displayName ?? item.slug ?? ''
          const summary = preview?.summary ?? item.summary
          // 徽标口径与技能侧逐档对齐：隐藏 / 归档 / 版本状态，全部走同一张映射表。
          // 版本三件套缺失时（旧响应或仅下发 awaiting 字段）按「发布中 / 发布失败」兜底，
          // 不把在途状态误报成「未上架」。
          const badgeStatus = hidden ? 'HIDDEN'
            : archived ? 'ARCHIVED'
              // 与技能侧同序：有待审更新时状态取在途版本（显示「更新待审核」），否则取头条版本。
              : preview?.status ?? headline?.status ?? published?.status
                ?? (item.publishError ? 'PUBLISH_FAILED' : item.awaitingPublishVersion ? 'PUBLISHING' : null)
          const badgeKey = pluginStatusLabelKey(badgeStatus, Boolean(published))
          // 已上架时优先用可见性策略给出的 statusKey：它会带上空间可见范围的差异说明，
          // 与市场卡片同一句话（技能侧列表同理）。
          const badgeLabel = !hidden && !archived && badgeStatus === 'PUBLISHED' && item.statusKey
            ? t(item.statusKey) : t(badgeKey)
          const hasPendingPreview = hasPluginPendingPreview(item)
          // 撤回的目标版本取自 ownerPreviewVersion（技能侧同源），单独取出便于在闭包里保持非空。
          const pendingPreviewVersion = hasPendingPreview ? ownerPreviewVersion?.version : undefined
          // 与技能侧同口径：没有版本就不占位；有待审更新时一律显示「待审 vX / 已上架 vY」。
          const versionLabel = preview && published
            ? t('mySkills.versionDifference', { version: preview.version, published: published.version })
            : headline?.version ? `v${headline.version}` : ''
          // 与技能侧同序：只读降级在前，待审可见范围申请在后（promotionRole 插件没有推广模型，不适用）。
          const managementNotes = [
            ...(ownerReadOnly ? [t('plugin.owned.ownerReadOnly')] : []),
            ...(item.managementState?.requestedVisibility
              ? [t('skillVisibility.pendingList', {
                visibility: t(`skillVisibility.${item.managementState.requestedVisibility}`),
              })]
              : []),
          ]
          const visibilityLabel = t(`publish.visibilityOptions.${item.visibility === 'PRIVATE' ? 'private' : item.visibility === 'NAMESPACE_ONLY' ? 'namespaceOnly' : 'public'}`)
          const coordinate = `@${item.namespace}/${item.slug}`
          const detailSearch = new URLSearchParams({ returnTo: toRouterPath(window.location.pathname, window.location.search) })
          return item.namespace && item.slug && (
          <DashboardItemCard
            key={item.id}
            // 插件行不套 `dense`：紧凑态在 md 以上把卡片钉成 124px，「等待发布」块是本页独有的
            // 第 4 行，会被挤出卡片边框（技能侧没有这一行，所以那边继续用 dense）。
            interactive={!hidden}
            analyticsId={hidden ? undefined : 'plugin.owned.open'}
            onClick={hidden ? undefined : () => openDetail(item)}
            className="relative border-border/70 hover:shadow-none"
            avatar={<SkillAvatar name={displayName} url={pluginAvatarPath(item.avatarUrl)} seed={`${item.namespace}/${item.slug}`} size="h-8 w-8 text-xs" />}
            titleText={displayName}
            title={hidden ? displayName : <a href={withBasePath(`/plugins/${item.namespace}/${encodeURIComponent(item.slug)}?${detailSearch}`)}
              className="block truncate rounded-sm hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
              onClick={event => {
                event.stopPropagation()
                if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
                event.preventDefault()
                openDetail(item)
              }}>{displayName}</a>}
            status={<StatusPill tone={lifecycleTone(badgeStatus)} className="shrink-0">{badgeLabel}</StatusPill>}
            actions={<>
              {writable && !archived && <Button data-analytics-id="plugin.owned.update.open" size="sm" variant="outline"
                className={`${styles.updateButton} ${styles.desktopUpdate}`} onClick={event => {
                  event.stopPropagation()
                  handleUpdate(item, displayName)
                }}><Upload aria-hidden="true" className="h-4 w-4" />{t('mySkills.update')}</Button>}
              {/* Keep the menu nonmodal so a new Dialog owns the focus trap during the handoff. */}
              <DropdownMenu modal={false}>
                <DropdownMenuTrigger asChild>
                  <Button size="icon" variant="outline" className={styles.moreButton}
                    title={t('mySkills.moreActions')} aria-label={t('mySkills.moreActionsFor', { skill: displayName })}
                    onClick={event => { event.stopPropagation(); moreTrigger.current = event.currentTarget }}
                    onKeyDown={event => { moreTrigger.current = event.currentTarget }}>
                    <MoreHorizontal aria-hidden="true" className="h-4 w-4" />
                  </Button>
                </DropdownMenuTrigger>
                <DropdownMenuContent align="end" className={styles.moreMenu} onClick={event => event.stopPropagation()}
                  onCloseAutoFocus={event => { if (archiveTarget || unarchiveTarget || restoreHiddenTarget || visibilityTarget || withdrawTarget) event.preventDefault() }}>
                  {!hidden && <DropdownMenuItem onSelect={() => deferMenuNavigation(() => openDetail(item))}>
                    <Eye aria-hidden="true" className="mr-2 h-4 w-4" />{t('mySkills.viewDetail')}
                  </DropdownMenuItem>}
                  <DropdownMenuItem onSelect={async () => {
                    try { await copyToClipboard(coordinate); toast.success(t('plugin.owned.coordinateCopied')) }
                    catch { toast.error(t('plugin.owned.coordinateCopyFailed')) }
                  }}><Copy aria-hidden="true" className="mr-2 h-4 w-4" />{t('plugin.owned.copyCoordinate')}</DropdownMenuItem>
                  {writable && !archived && <DropdownMenuItem data-analytics-id="plugin.owned.update.open" className={styles.mobileUpdate}
                    onSelect={() => deferMenuNavigation(() => handleUpdate(item, displayName))}>
                    <Upload aria-hidden="true" className="mr-2 h-4 w-4" />{t('mySkills.update')}
                  </DropdownMenuItem>}
                  {writable && item.status === 'ACTIVE' && Boolean(published) && <><DropdownMenuSeparator /><DropdownMenuItem data-analytics-id="plugin.owned.visibility.open" disabled={hasPendingPreview}
                    onSelect={() => setVisibilityTarget({ namespace: item.namespace!, slug: item.slug!, visibility: item.visibility ?? 'PUBLIC' })}>
                    <Eye aria-hidden="true" className="mr-2 h-4 w-4" />{t('skillVisibility.title')}
                  </DropdownMenuItem></>}
                  {writable && pendingPreviewVersion && (
                    <DropdownMenuItem data-analytics-id="plugin.owned.review.withdraw"
                      onSelect={() => setWithdrawTarget({ namespace: item.namespace!, slug: item.slug!, version: pendingPreviewVersion, name: displayName })}>
                      <Undo2 aria-hidden="true" className="mr-2 h-4 w-4" />{t('mySkills.withdrawReview')}
                    </DropdownMenuItem>
                  )}
                  {/* 与技能侧同形：有待审更新时只给撤回（归档与撤回互斥），归档另需有已上架版本；
                      恢复隐藏只归超管且只在「已隐藏」视图给出。 */}
                  {writable && (archived
                    ? <><DropdownMenuSeparator /><DropdownMenuItem data-analytics-id="plugin.owned.unarchive.request"
                      onSelect={() => setUnarchiveTarget({ namespace: item.namespace!, slug: item.slug!, name: displayName })}>
                      <RotateCcw aria-hidden="true" className="mr-2 h-4 w-4" />{t('mySkills.unarchive')}
                    </DropdownMenuItem></>
                    : published && !hasPendingPreview ? <><DropdownMenuSeparator /><DropdownMenuItem data-analytics-id="plugin.owned.archive.request" className={styles.dangerAction}
                      onSelect={() => setArchiveTarget({ namespace: item.namespace!, slug: item.slug!, name: displayName })}>
                      <Archive aria-hidden="true" className="mr-2 h-4 w-4" />{t('mySkills.archive')}
                    </DropdownMenuItem></> : null)}
                  {canRestoreHidden && <><DropdownMenuSeparator /><DropdownMenuItem data-analytics-id="plugin.owned.restore.request"
                    onSelect={() => setRestoreHiddenTarget({ namespace: item.namespace!, slug: item.slug!, pluginId: item.id, name: displayName })}>
                    <RotateCcw aria-hidden="true" className="mr-2 h-4 w-4" />{t('mySkills.restoreHidden')}
                  </DropdownMenuItem></>}
                </DropdownMenuContent>
              </DropdownMenu>
            </>}
            summary={summary?.trim() ? summary : t('mySkills.noSummary')}
            summaryTitle={summary?.trim() ? summary : undefined}
            meta={<>
              <DashboardItemMeta className={styles.coordinate} title={coordinate}
                icon={<Package aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />}>{coordinate}</DashboardItemMeta>
              <DashboardItemMeta className={styles.visibility}
                title={t('skillVisibility.current', { visibility: t(`skillVisibility.${item.visibility ?? 'PUBLIC'}`) })}
                icon={item.visibility === 'PRIVATE' ? <LockKeyhole aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />
                  : item.visibility === 'NAMESPACE_ONLY' ? <Users aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />
                    : <Globe aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />}>{visibilityLabel}</DashboardItemMeta>
              {versionLabel && <span className={`${styles.version} truncate ${preview && published ? styles.pendingVersion : 'font-mono'}`}>{versionLabel}</span>}
              <DashboardItemMeta className={styles.downloads} title={t('plugin.pages.copies', { count: item.promptCopyCount ?? 0 })}
                icon={<Copy aria-hidden="true" strokeWidth={1.65} className="h-[13px] w-[13px] shrink-0" />}>
                {formatCompactCount(item.promptCopyCount ?? 0)}
              </DashboardItemMeta>
              {/* Portal overlays also bubble through the card React tree. */}
              <span className="contents" onClick={event => event.stopPropagation()}>
                <Dialog>
                  <DialogTrigger asChild>
                    <button type="button" className={styles.infoButton} aria-label={t('plugin.owned.metadataDetailsFor', { plugin: displayName })}>
                      <Info aria-hidden="true" className="h-[13px] w-[13px] shrink-0" />
                      <span className="truncate">{managementNotes[0] ?? t('plugin.owned.metadataDetails')}</span>
                      {managementNotes.length > 1 && <span className="shrink-0">+{managementNotes.length - 1}</span>}
                    </button>
                  </DialogTrigger>
                  <DialogContent>
                    <DialogHeader>
                      <DialogTitle>{t('plugin.owned.metadataDetails')}</DialogTitle>
                      <DialogDescription className="break-words [overflow-wrap:anywhere]">{displayName}</DialogDescription>
                    </DialogHeader>
                    <div className="space-y-3 text-sm [overflow-wrap:anywhere]">
                      <p className="font-mono">{coordinate}</p>
                      <p>{summary?.trim() ? summary : t('mySkills.noSummary')}</p>
                      <p>{t('skillVisibility.current', { visibility: t(`skillVisibility.${item.visibility ?? 'PUBLIC'}`) })}</p>
                      {versionLabel && <p>{versionLabel}</p>}
                      <p>{t('plugin.pages.copies', { count: item.promptCopyCount ?? 0 })}: {item.promptCopyCount ?? 0}</p>
                      {managementNotes.map(note => <p key={note} role="status">{note}</p>)}
                    </div>
                  </DialogContent>
                </Dialog>
              </span>
            </>}
          >
            {noticeText(item, t)}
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
          )
        })}
      </div>
      )}
      {plugins.data && total > PAGE_SIZE && (
        <Pagination analyticsId="plugin.owned.paginate" page={Math.min(page, totalPages - 1)} totalPages={totalPages}
          onPageChange={next => updateSearch({ page: next })} />
      )}

      {visibilityTarget && <PluginVisibilityDialog {...visibilityTarget} open hideTrigger
        onOpenChange={open => { if (!open) setVisibilityTarget(null) }} onCloseAutoFocus={restoreMoreFocus} />}

      <ConfirmDialog onCloseAutoFocus={restoreMoreFocus} confirmAnalyticsId="plugin.owned.archive.confirm" cancelAnalyticsId="plugin.owned.archive.cancel"
        open={!!archiveTarget}
        onOpenChange={open => { if (!open) setArchiveTarget(null) }}
        title={t('plugin.owned.archiveConfirmTitle')}
        description={archiveTarget ? t('plugin.owned.archiveConfirmDescription', { plugin: archiveTarget.name }) : ''}
        confirmText={t('mySkills.archive')}
        onConfirm={handleArchive}
      />

      <ConfirmDialog onCloseAutoFocus={restoreMoreFocus} confirmAnalyticsId="plugin.owned.unarchive.confirm" cancelAnalyticsId="plugin.owned.unarchive.cancel"
        open={!!unarchiveTarget}
        onOpenChange={open => { if (!open) setUnarchiveTarget(null) }}
        title={t('plugin.owned.unarchiveConfirmTitle')}
        description={unarchiveTarget ? t('plugin.owned.unarchiveConfirmDescription', { plugin: unarchiveTarget.name }) : ''}
        confirmText={t('mySkills.unarchive')}
        onConfirm={handleUnarchive}
      />

      <ConfirmDialog onCloseAutoFocus={restoreMoreFocus} confirmAnalyticsId="plugin.owned.restore.confirm" cancelAnalyticsId="plugin.owned.restore.cancel"
        open={!!restoreHiddenTarget}
        onOpenChange={open => { if (!open) setRestoreHiddenTarget(null) }}
        title={t('plugin.owned.restoreHiddenConfirmTitle')}
        description={restoreHiddenTarget ? t('plugin.owned.restoreHiddenConfirmDescription', { plugin: restoreHiddenTarget.name }) : ''}
        confirmText={t('mySkills.restoreHidden')}
        onConfirm={handleRestoreHidden}
      />

      <ConfirmDialog
        onCloseAutoFocus={restoreMoreFocus}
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
    </div>
  )
}

/** 已上架版本的说明句；没有说明句时不占位，避免整行被空白撑高。 */
function noticeText(item: PluginSummary, t: (key: string) => string) {
  if (item.status === 'ARCHIVED' || item.hidden) return null
  return item.noticeKey ? <p className="text-sm text-muted-foreground">{t(item.noticeKey)}</p> : null
}
