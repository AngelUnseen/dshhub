/**
 * 发布页右栏「发布设置」——技能页与插件页共用同一份实现。
 *
 * 之前两页各写一遍：技能页内联在 `pages/dashboard/publish.tsx`，插件页是
 * `features/plugin/publish-settings.tsx`。差异只有文案键与「是否显示可见范围提示」，
 * 结构、间距、加载态、空值行为全部应当一致，所以收敛成一个组件。
 *
 * 三条与技能页对齐的行为（此前插件页是反的）：
 * 1. 命名空间**可清空**（不是 disabled 的占位项），因为「没选空间」是一个合法中间态；
 * 2. 选项显示 `displayName (@slug)`，只显示 slug 会让同名空间无法区分；
 * 3. 加载中用 shimmer 占位，不用一行文字把右栏顶高再抽走。
 */

import { useTranslation } from 'react-i18next'
import { useMyNamespaces } from '@/shared/hooks/use-namespace-queries'
import { Label } from '@/shared/ui/label'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
  normalizeSelectValue,
} from '@/shared/ui/select'
import { cn } from '@/shared/lib/utils'

const EMPTY_NAMESPACE_VALUE = '__select_namespace__'

export interface PublishSettingsPanelProps {
  namespace: string
  visibility: string
  onNamespaceChange: (namespace: string) => void
  onVisibilityChange: (visibility: string) => void
  /** 空间下拉的 DOM id；缺项汇总按这个 id 跳焦，两页各自保持原有 id。 */
  namespaceFieldId: string
  visibilityFieldId: string
  namespaceLabelKey?: string
  namespaceHelpKey?: string
  visibilityLabelKey?: string
  attempted?: boolean
  namespaceDisabled?: boolean
  visibilityDisabled?: boolean
  /**
   * 插件页需要一句「这个范围进不进索引」的即时提示；技能页只有审核说明。
   * 开着就渲染 `plugin.visibility.formHint.*`，否则只渲染审核说明。
   */
  showVisibilityHint?: boolean
  headingId?: string
  /**
   * 埋点 id 由调用方以字面量传入（`skill.publish.namespace.interact` / `plugin.submit.namespace.interact`），
   * 面板本身只做转发。这样埋点清单里每个 id 仍然可追溯到具体页面，不会出现拼出来的动态值。
   */
  namespaceAnalyticsId?: string
  visibilityAnalyticsId?: string
}

/** 可见范围提示：插件页的三档文案。 */
function pluginVisibilityHintKey(visibility: string): string {
  switch (visibility) {
    case 'NAMESPACE_ONLY':
      return 'plugin.visibility.formHint.namespaceOnly'
    case 'PRIVATE':
      return 'plugin.visibility.formHint.private'
    case 'PUBLIC':
    default:
      return 'plugin.visibility.formHint.public'
  }
}

export function PublishSettingsPanel({
  namespace,
  visibility,
  onNamespaceChange,
  onVisibilityChange,
  namespaceFieldId,
  visibilityFieldId,
  namespaceLabelKey = 'publish.namespace',
  namespaceHelpKey,
  visibilityLabelKey = 'publish.visibility',
  attempted = false,
  namespaceDisabled = false,
  visibilityDisabled = false,
  showVisibilityHint = false,
  headingId = 'publish-settings-heading',
  namespaceAnalyticsId,
  visibilityAnalyticsId,
}: PublishSettingsPanelProps) {
  const { t } = useTranslation()
  const namespaces = useMyNamespaces()
  const spaces = namespaces.data ?? []
  const selected = spaces.find(space => space.slug === namespace)
  // GLOBAL 空间没有「空间成员」这层，NAMESPACE_ONLY 对它等于「仅登录用户可见」。
  const namespaceOnlyLabel = selected?.type === 'GLOBAL'
    ? t('publish.visibilityOptions.loggedInUsersOnly')
    : t('publish.visibilityOptions.namespaceOnly')
  const visibilityHelpId = `${visibilityFieldId}-help`

  return (
    <aside
      aria-labelledby={headingId}
      className="min-w-0 self-start rounded-xl bg-muted/40 p-5 sm:p-6 lg:sticky lg:top-24 lg:col-start-2 lg:row-start-1 lg:row-span-3"
    >
      <h2 id={headingId} className="text-lg font-semibold">{t('publish.settings')}</h2>
      <div className="mt-6 space-y-6">
        <div className="space-y-3">
          <Label htmlFor={namespaceFieldId}>
            {t(namespaceLabelKey)} <span className="text-destructive">*</span>
          </Label>
          {namespaces.isPending ? <div className="h-11 animate-shimmer rounded-lg" /> : (
            <Select
              disabled={namespaceDisabled}
              value={normalizeSelectValue(namespace) ?? EMPTY_NAMESPACE_VALUE}
              onValueChange={value => onNamespaceChange(value === EMPTY_NAMESPACE_VALUE ? '' : value)}
            >
              <SelectTrigger
                id={namespaceFieldId}
                data-analytics-id={namespaceAnalyticsId}
                aria-invalid={attempted && !namespace}
                aria-describedby={namespaceHelpKey ? `${namespaceFieldId}-help` : undefined}
              >
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                <SelectItem value={EMPTY_NAMESPACE_VALUE}>{t('publish.selectNamespace')}</SelectItem>
                {spaces.map(space => (
                  <SelectItem key={space.slug} value={space.slug}>
                    {space.displayName} (@{space.slug})
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          )}
          {namespaces.isError && (
            <p role="alert" className="text-sm text-destructive">{t('plugin.submit.namespace.loadFailed')}</p>
          )}
          {namespaceHelpKey && (
            <p id={`${namespaceFieldId}-help`} className="text-xs leading-5 text-muted-foreground">
              {t(namespaceHelpKey)}
            </p>
          )}
        </div>

        <div className="space-y-3">
          <Label htmlFor={visibilityFieldId}>
            {t(visibilityLabelKey)} <span className="text-destructive">*</span>
          </Label>
          <Select value={visibility} onValueChange={onVisibilityChange} disabled={visibilityDisabled}>
            <SelectTrigger
              id={visibilityFieldId}
              data-analytics-id={visibilityAnalyticsId}
              aria-describedby={visibilityHelpId}
              aria-invalid={attempted && !visibility}
            >
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              <SelectItem value="PUBLIC">{t('publish.visibilityOptions.public')}</SelectItem>
              <SelectItem value="NAMESPACE_ONLY">{namespaceOnlyLabel}</SelectItem>
              <SelectItem value="PRIVATE">{t('publish.visibilityOptions.private')}</SelectItem>
            </SelectContent>
          </Select>
          {showVisibilityHint && (
            <p
              id={visibilityHelpId}
              className={cn(
                'text-xs leading-5',
                visibility === 'PUBLIC' ? 'text-muted-foreground' : 'text-amber-700 dark:text-amber-400',
              )}
            >
              {t(pluginVisibilityHintKey(visibility))}
            </p>
          )}
          <p className="text-xs leading-5 text-muted-foreground">{t('publish.reviewNotice.description')}</p>
        </div>
      </div>
    </aside>
  )
}
