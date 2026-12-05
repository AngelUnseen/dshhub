/**
 * 插件提交页右栏「发布设置」（design §10.2 三条硬约束）。
 *
 * 1. 命名空间与可见范围常驻 sticky 右栏；
 * 2. 可见范围必选无留空，三档标签复用技能侧的 `publish.visibilityOptions.*`；
 * 3. 可用性只来自 `GET /api/web/plugins/submit-capabilities`，不可用的空间**置灰不隐藏**。
 *
 * 可见范围的值由调用方持有（就是提交 DTO 的 `visibility`），本组件不另存副本，
 * 因此弹窗的「可见性」行能在变更时即时同步（S25 ④）。
 */

import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { Label } from '@/shared/ui/label'
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
  normalizeSelectValue,
} from '@/shared/ui/select'
import {
  pluginSubmitDisabledHintKey,
  pluginSubmitDisabledHintKeyForSpace,
} from './plugin-submit-capability'
import { getSubmitCapabilities, type PluginSubmissionVisibility } from './plugin-submission-service'

const EMPTY_NAMESPACE_VALUE = '__select_plugin_namespace__'

/** 三处入口与提交页空间选择器共用的唯一能力查询（design §10.1，staleTime 60s）。 */
export function usePluginSubmitCapability() {
  return useQuery({
    queryKey: ['plugins', 'submit-capability'],
    queryFn: getSubmitCapabilities,
    staleTime: 60_000,
  })
}

export interface PluginPublishSettingsProps {
  namespace: string
  visibility: PluginSubmissionVisibility
  onNamespaceChange: (namespace: string) => void
  onVisibilityChange: (visibility: PluginSubmissionVisibility) => void
  attempted?: boolean
}

function visibilityHintKey(visibility: PluginSubmissionVisibility): string {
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

/** 右栏 sticky 设置区；不读取技能发布页的 6 个查询参数（回归红线 1）。 */
export function PluginPublishSettings({
  namespace,
  visibility,
  onNamespaceChange,
  onVisibilityChange,
  attempted = false,
}: PluginPublishSettingsProps) {
  const { t } = useTranslation()
  const capability = usePluginSubmitCapability()
  const spaces = capability.data?.namespaces ?? []
  const selectedSpace = spaces.find((space) => space.namespace === namespace)
  const globalDisabled = capability.data !== undefined && !capability.data.available
  const namespaceDisabled = globalDisabled || (!selectedSpace && namespace.length > 0)
    || (selectedSpace !== undefined && !selectedSpace.available)
  const namespaceHint = selectedSpace && !selectedSpace.available
    ? t(pluginSubmitDisabledHintKeyForSpace(selectedSpace, capability.data?.reasonCode))
    : globalDisabled
      ? t(pluginSubmitDisabledHintKey(capability.data?.reasonCode))
      : null

  return (
    <aside
      aria-labelledby="plugin-submit-settings-heading"
      className="min-w-0 self-start rounded-xl bg-muted/40 p-5 sm:p-6 lg:sticky lg:top-24 lg:col-start-2 lg:row-start-1 lg:row-span-3"
    >
      <h2 id="plugin-submit-settings-heading" className="text-lg font-semibold">{t('publish.settings')}</h2>
      <div className="mt-6 space-y-6">
        <div className="space-y-3">
          <Label htmlFor="plugin-submit-namespace">
            {t('plugin.submit.namespace.label')} <span className="text-destructive">*</span>
          </Label>
          {capability.isPending ? (
            <div className="h-11 animate-shimmer rounded-lg" aria-busy="true" aria-label={t('plugin.submit.namespace.label')} />
          ) : (
            <Select
              value={normalizeSelectValue(namespace) ?? EMPTY_NAMESPACE_VALUE}
              onValueChange={(value) => onNamespaceChange(value === EMPTY_NAMESPACE_VALUE ? '' : value)}
              disabled={namespaceDisabled}
            >
              <SelectTrigger
                id="plugin-submit-namespace"
                aria-invalid={attempted && !namespace}
                aria-describedby={namespaceHint ? 'plugin-submit-namespace-hint' : undefined}
              >
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                <SelectItem value={EMPTY_NAMESPACE_VALUE} disabled>{t('plugin.submit.namespace.placeholder')}</SelectItem>
                {spaces.map((space) => (
                  <SelectItem key={space.namespace} value={space.namespace} disabled={!space.available}>
                    {space.namespace}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          )}
          {namespaceHint && (
            <p id="plugin-submit-namespace-hint" role="status" className="text-xs leading-5 text-muted-foreground">
              {namespaceHint}
            </p>
          )}
          {capability.isError && (
            <p role="alert" className="text-sm text-destructive">{t('plugin.submit.namespace.loadFailed')}</p>
          )}
          <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.namespace.help')}</p>
        </div>

        <div className="space-y-3">
          <Label htmlFor="plugin-submit-visibility">
            {t('plugin.submit.visibility.label')} <span className="text-destructive">*</span>
          </Label>
          <Select
            value={visibility}
            onValueChange={(value) => onVisibilityChange(value as PluginSubmissionVisibility)}
          >
            <SelectTrigger
              id="plugin-submit-visibility"
              aria-describedby="plugin-submit-visibility-hint"
              aria-invalid={attempted && !visibility}
            >
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              <SelectItem value="PUBLIC">{t('publish.visibilityOptions.public')}</SelectItem>
              <SelectItem value="NAMESPACE_ONLY">{t('publish.visibilityOptions.namespaceOnly')}</SelectItem>
              <SelectItem value="PRIVATE">{t('publish.visibilityOptions.private')}</SelectItem>
            </SelectContent>
          </Select>
          <p
            id="plugin-submit-visibility-hint"
            className={
              visibility === 'PUBLIC'
                ? 'text-xs leading-5 text-muted-foreground'
                : 'text-xs leading-5 text-amber-700 dark:text-amber-400'
            }
          >
            {t(visibilityHintKey(visibility))}
          </p>
          <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.visibility.help')}</p>
        </div>
      </div>
    </aside>
  )
}
