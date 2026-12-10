/**
 * 插件发布页（design §10.2、§4.1、S25）。
 *
 * 版式以技能发布页 `/skills/publish` 为基准：
 * - 页头只有标题 + 副标题（没有返回、没有右侧动作）；
 * - 左列是三个独立 grid item：来源 / 基本信息 / 自动解析，`gap-y-10`，只有「自动解析」前有分隔线；
 * - 右栏 sticky「发布设置」与技能页共用 `PublishSettingsPanel`；
 * - 页脚只有一颗「下一步：确认」，缺项时点击跳焦到第一个缺失字段。
 *
 * 数据链路是两段式（决策定稿 §二）：
 * 1. 选完来源即 `POST /plugins/preview`（**不带空间**），拿到 `fileId` + 包坐标 + warnings；
 * 2. 点「确认发布」才 `POST /plugins/{ns}/publish`，请求体只有 `fileId / visibility / confirmWarnings`。
 *
 * 页面不再调用 `/plugins/submissions` 与 `/plugins/git/preflight`——这两个端点在服务端不存在。
 */

import { useRef, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { useNavigate, useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { Pencil } from 'lucide-react'
import { packageFolderAsZip } from '@/features/publish/folder-zip'
import { UploadZone } from '@/features/publish/upload-zone'
import { PublishSettingsPanel } from '@/features/publish/publish-settings-panel'
import { PublishConfirmDialog, type PublishConfirmSummary } from '@/features/publish/publish-confirm-dialog'
import { PresentationEditor } from '@/features/publish/presentation-editor'
import { MarkdownRenderer } from '@/features/skill/markdown-renderer'
import { PluginSubmitResult, type PluginSubmissionSnapshot, type PluginSubmitState } from '@/features/plugin/plugin-submit-result'
import { pluginSlugFromPackageName } from '@/features/plugin/plugin-slug'
import {
  describeSubmissionError,
  previewPlugin,
  publishPlugin,
  type PluginPreviewResult,
  type PluginSubmissionVisibility,
  type PluginSubmissionSourceType,
} from '@/features/plugin/plugin-submission-service'
import { DashboardPageHeader } from '@/shared/components/dashboard-page-header'
import { ConfirmDialog } from '@/shared/components/confirm-dialog'
import { useMyNamespaces } from '@/shared/hooks/use-namespace-queries'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Textarea } from '@/shared/ui/textarea'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'
import { Dialog, DialogContent, DialogTitle } from '@/shared/ui/dialog'

function readNamespacePrefill(search: unknown): string {
  if (typeof search !== 'object' || search === null || !('namespace' in search)) {
    return ''
  }
  const candidate = (search as { namespace?: unknown }).namespace
  return typeof candidate === 'string' ? candidate : ''
}

/** 未压缩体积：超过 1 MiB 用 MiB，否则 KB。只做展示，不参与判定。 */
function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '—'
  const mib = bytes / (1024 * 1024)
  if (mib >= 1) return `${mib.toFixed(1)} MiB`
  return `${(bytes / 1024).toFixed(1)} KB`
}

/** 发布页（T09 负责路由挂载；本组件不注册路由）。 */
export function PluginPublishPage() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const search = useSearch({ strict: false })
  const namespaces = useMyNamespaces()
  const spaces = namespaces.data ?? []
  const prefill = readNamespacePrefill(search)

  const [sourceType, setSourceType] = useState<PluginSubmissionSourceType>('zip')
  const [gitUrl, setGitUrl] = useState('')
  const [packageFile, setPackageFile] = useState<File | null>(null)
  const [isPackaging, setIsPackaging] = useState(false)
  const [preview, setPreview] = useState<PluginPreviewResult | null>(null)
  const [previewStatus, setPreviewStatus] = useState<'idle' | 'reading' | 'ready' | 'error'>('idle')
  const [previewError, setPreviewError] = useState<string | undefined>(undefined)
  const [displayName, setDisplayName] = useState('')
  const [shortDescription, setShortDescription] = useState('')
  const [overview, setOverview] = useState('')
  const [overviewEditorOpen, setOverviewEditorOpen] = useState(false)
  const [viewOverview, setViewOverview] = useState(false)
  const [namespace, setNamespace] = useState(prefill)
  const [visibility, setVisibility] = useState<PluginSubmissionVisibility>('PUBLIC')
  const [attempted, setAttempted] = useState(false)
  const [confirmOpen, setConfirmOpen] = useState(false)
  const [warningOpen, setWarningOpen] = useState(false)
  const [submission, setSubmission] = useState<PluginSubmitState | null>(null)
  const [submitting, setSubmitting] = useState(false)
  const displayNameEdited = useRef(false)
  const shortDescriptionEdited = useRef(false)
  const overviewEdited = useRef(false)
  /** 解析与打包都是异步的；换文件后旧响应必须丢弃，否则会把上一个包的坐标写进表单。 */
  const generation = useRef(0)

  const sourceValue = sourceType === 'zip' ? packageFile?.name ?? '' : gitUrl.trim()
  const previewReady = previewStatus === 'ready' && preview !== null && preview.sourceType === sourceType
  // 深链带来的空间不在我的可写列表里：提示一次，并且不允许继续（否则只会在 publish 拿到 403）。
  const spaceUnavailable = prefill.length > 0 && namespaces.isSuccess
    && !spaces.some(space => space.slug === namespace)
  const canProceed = sourceValue.length > 0 && previewReady && namespace.length > 0
    && !spaceUnavailable && !isPackaging && !submitting

  const runPreview = async (input: { kind: 'zip'; file: File } | { kind: 'git'; url: string }) => {
    const current = ++generation.current
    setPreview(null)
    setPreviewStatus('reading')
    setPreviewError(undefined)
    try {
      const result = await previewPlugin(input.kind === 'zip'
        ? { sourceType: 'zip', packageFile: input.file }
        : { sourceType: 'git', gitUrl: input.url })
      if (current !== generation.current) return
      setPreview(result)
      setPreviewStatus('ready')
      // 包内自带的展示信息只做预填建议；用户改过之后就不再覆盖。
      if (!displayNameEdited.current) setDisplayName(result.presentation.displayName ?? result.packageName)
      if (!shortDescriptionEdited.current) setShortDescription(result.presentation.shortDescription ?? '')
      if (!overviewEdited.current) setOverview(result.presentation.overview ?? '')
    } catch (cause) {
      if (current !== generation.current) return
      const descriptor = describeSubmissionError(cause)
      setPreviewStatus('error')
      // 读包失败一律给「无法读取插件包…」这一句（与技能侧同一句式）：
      // 未知码 / 非协议异常若落到「操作未完成，请联系管理员」，用户既看不出是包的问题，
      // 也没有可执行的下一步。只有已知码才用它的专属文案。
      setPreviewError(t(descriptor.known ? descriptor.i18nKey : 'plugin.submit.preview.failed'))
      // 只记录机器可读的错误码，不打印请求体、Cookie 或本地化文案。
      console.error('Plugin preview failed', { errorCode: descriptor.errorCode })
    }
  }

  const handleFileSelect = (file: File) => {
    setPackageFile(file)
    displayNameEdited.current = false
    shortDescriptionEdited.current = false
    overviewEdited.current = false
    setDisplayName('')
    setShortDescription('')
    setOverview('')
    void runPreview({ kind: 'zip', file })
  }

  const handleFolderSelect = async (files: File[]) => {
    const current = ++generation.current
    setIsPackaging(true)
    try {
      const zip = await packageFolderAsZip(files)
      if (current !== generation.current) return
      setIsPackaging(false)
      handleFileSelect(zip)
    } catch (cause) {
      if (current === generation.current) {
        setPreviewStatus('error')
        setPreviewError(t('publish.folderPackagingFailed'))
      }
      console.error('Plugin folder packaging failed', cause)
    } finally {
      if (current === generation.current) setIsPackaging(false)
    }
  }

  const handleRemoveFile = () => {
    generation.current += 1
    setPackageFile(null)
    setPreview(null)
    setPreviewStatus('idle')
    setPreviewError(undefined)
    setDisplayName('')
    setShortDescription('')
    setOverview('')
    displayNameEdited.current = false
    shortDescriptionEdited.current = false
    overviewEdited.current = false
  }

  const handleSourceChange = (value: string) => {
    generation.current += 1
    setSourceType(value as PluginSubmissionSourceType)
    setPreview(null)
    setPreviewStatus('idle')
    setPreviewError(undefined)
    setAttempted(false)
  }

  const retryPreview = () => {
    if (sourceType === 'zip' && packageFile) {
      void runPreview({ kind: 'zip', file: packageFile })
    } else if (sourceType === 'git' && gitUrl.trim()) {
      void runPreview({ kind: 'git', url: gitUrl.trim() })
    }
  }

  const submit = async (confirmWarnings: string[]) => {
    if (submitting || !preview || !previewReady) return
    setWarningOpen(false)
    setConfirmOpen(false)
    setSubmitting(true)
    setSubmission({ kind: 'submitting' })
    try {
      const result = await publishPlugin({
        namespace,
        fileId: preview.fileId,
        visibility,
        confirmWarnings,
        displayName,
        shortDescription,
        overview,
      })
      setSubmission({
        kind: 'accepted',
        result,
        // 受理响应只回 versionId/status/pollAfterMs/guidance，坐标只能取提交前的冻结值。
        submitted: { namespace, packageName: preview.packageName, version: preview.version },
      })
      void queryClient.invalidateQueries({ queryKey: ['plugins', 'inFlight'] })
    } catch (cause) {
      const descriptor = describeSubmissionError(cause)
      setSubmission({ kind: 'error', descriptor })
      toast.error(t(descriptor.i18nKey))
      console.error('Plugin publish failed', { errorCode: descriptor.errorCode })
    } finally {
      setSubmitting(false)
    }
  }

  const focusField = (id: string) => {
    const field = document.getElementById(id)
    field?.scrollIntoView?.({ block: 'center' })
    field?.focus()
  }

  const missingFields = [
    { id: 'plugin-source-section', invalid: sourceValue.length === 0, label: 'plugin.submit.source.title' },
    { id: 'plugin-submit-namespace', invalid: namespace.length === 0, label: 'plugin.submit.namespace.label' },
  ].filter(field => field.invalid)

  const handleNext = () => {
    setAttempted(true)
    if (canProceed) {
      setConfirmOpen(true)
      return
    }
    focusField(missingFields[0]?.id ?? 'plugin-form-heading')
  }

  const handleConfirmPublish = () => {
    if (!preview || !previewReady) return
    // 先确认再受理：preview 已经给出 warnings 码，不必像技能页那样「故意被拒一次再重发」。
    if (preview.warnings.length > 0) {
      setConfirmOpen(false)
      setWarningOpen(true)
      return
    }
    void submit([])
  }

  const confirmSummary: PublishConfirmSummary = {
    displayName,
    namespace,
    packageName: preview?.packageName ?? '',
    visibility,
    version: preview?.version ?? null,
    shortDescription: shortDescription.trim() ? shortDescription : null,
    namespaceType: spaces.find(space => space.slug === namespace)?.type,
  }

  /** 「查看本次提交」：与技能侧一样不按状态设限，未上架的版本由作者本人可见。 */
  const openSubmissionDetail = (submitted: PluginSubmissionSnapshot) => {
    const slug = pluginSlugFromPackageName(submitted.packageName)
    if (!slug) {
      void navigate({ to: '/dashboard/plugins' })
      return
    }
    void navigate({ to: '/plugins/$namespace/$slug', params: { namespace: submitted.namespace, slug } })
  }

  return (
    <div className="mx-auto w-full max-w-[1200px] animate-fade-up">
      {submission && (
        <PluginSubmitResult
          state={submission}
          onReturnToForm={() => {
            setSubmission(null)
            requestAnimationFrame(() => focusField('plugin-submit-next'))
          }}
          onRetry={() => {
            setSubmission(null)
            requestAnimationFrame(() => focusField('plugin-submit-next'))
          }}
          onViewMyPlugins={() => { void navigate({ to: '/dashboard/plugins' }) }}
          onViewSubmission={openSubmissionDetail}
        />
      )}
      <div hidden={!!submission} inert={!!submission} className="space-y-8">
        <div id="plugin-form-heading" tabIndex={-1}>
          <DashboardPageHeader title={t('plugin.submit.title')} subtitle={t('plugin.submit.subtitle')} />
        </div>

        {spaceUnavailable && (
          <p role="alert" className="rounded-lg border border-destructive/30 bg-destructive/5 p-4 text-sm text-destructive">
            {t('plugin.pages.spaceUnavailable')}
          </p>
        )}

        {attempted && missingFields.length > 0 && (
          <div role="alert" className="rounded-lg border border-destructive/30 bg-destructive/5 p-4 text-destructive">
            <p>{t('plugin.submit.action.missingSummary')}</p>
            <div className="mt-2 flex flex-wrap gap-x-4 gap-y-2">
              {missingFields.map(field => (
                <button key={field.id} type="button" className="underline underline-offset-4" onClick={() => focusField(field.id)}>
                  {t(field.label)}
                </button>
              ))}
            </div>
          </div>
        )}

        <div className="grid min-w-0 gap-x-10 gap-y-10 lg:grid-cols-[minmax(0,1fr)_344px]">
          <section
            id="plugin-source-section"
            tabIndex={-1}
            aria-labelledby="plugin-source-heading"
            aria-invalid={attempted && sourceValue.length === 0}
            className="min-w-0 space-y-3 scroll-mt-24 lg:col-start-1 lg:row-start-1"
          >
            <h2 id="plugin-source-heading" className="text-base font-semibold">
              {t('plugin.submit.source.title')} <span className="text-destructive">*</span>
            </h2>
            <Tabs value={sourceType} onValueChange={handleSourceChange}>
              <TabsList className="mb-3 w-full flex-wrap gap-4">
                <TabsTrigger value="git">{t('plugin.submit.source.tab.git')}</TabsTrigger>
                <TabsTrigger value="zip">{t('plugin.submit.source.tab.package')}</TabsTrigger>
              </TabsList>

              <TabsContent value="git" className="space-y-2">
                <Label htmlFor="plugin-source-git-url">{t('plugin.submit.source.git.url')}</Label>
                <Input
                  id="plugin-source-git-url"
                  aria-label={t('plugin.submit.source.git.url')}
                  value={gitUrl}
                  maxLength={1000}
                  disabled={submitting}
                  aria-invalid={attempted && gitUrl.trim().length === 0}
                  onChange={(event) => {
                    setGitUrl(event.target.value)
                    generation.current += 1
                    setPreview(null)
                    setPreviewStatus('idle')
                    setPreviewError(undefined)
                  }}
                />
                <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.source.git.urlHint')}</p>
                <div className="flex flex-wrap items-center gap-3 pt-1">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    data-testid="plugin-git-resolve"
                    disabled={!gitUrl.trim() || previewStatus === 'reading' || submitting}
                    onClick={() => { void runPreview({ kind: 'git', url: gitUrl.trim() }) }}
                  >
                    {previewStatus === 'reading'
                      ? t('plugin.submit.source.git.resolving')
                      : t('plugin.submit.source.git.resolve')}
                  </Button>
                  {previewStatus === 'ready' && preview?.resolved && (
                    <p role="status" data-testid="plugin-git-resolve-result" className="text-xs text-muted-foreground">
                      {t('plugin.submit.source.git.resolved', { branch: preview.resolved.branch, commit: preview.resolved.commit.slice(0, 8) })}
                    </p>
                  )}
                  {previewStatus === 'error' && previewError && (
                    <p role="alert" data-testid="plugin-git-resolve-error" className="text-xs text-destructive">{previewError}</p>
                  )}
                </div>
              </TabsContent>

              <TabsContent value="zip" className="space-y-2">
                <UploadZone
                  formatHint={t('plugin.submit.source.package.hint')}
                  previewErrorFallbackKey="plugin.submit.preview.failed"
                  analyticsId="plugin.package.select"
                  folderAnalyticsId="plugin.package.folder.select"
                  pickerAnalyticsId="plugin.package.folder.open"
                  selectedFile={packageFile}
                  previewStatus={packageFile ? previewStatus : 'idle'}
                  previewError={previewError}
                  isPackaging={isPackaging}
                  onFileSelect={handleFileSelect}
                  onFolderSelect={handleFolderSelect}
                  onRemove={handleRemoveFile}
                  disabled={submitting}
                />
                {packageFile && previewStatus === 'error' && (
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    data-testid="plugin-preview-retry"
                    disabled={submitting}
                    onClick={retryPreview}
                  >
                    {t('plugin.submit.preview.retry')}
                  </Button>
                )}
                {attempted && !packageFile && (
                  <p role="alert" className="text-sm text-destructive">{t('plugin.submit.source.required')}</p>
                )}
              </TabsContent>
            </Tabs>
          </section>

          <section aria-labelledby="plugin-identity-heading" className="min-w-0 space-y-5 lg:col-start-1 lg:row-start-2">
            <h2 id="plugin-identity-heading" className="text-lg font-semibold">{t('publish.form.identity')}</h2>
            <div className="grid min-w-0 gap-6 sm:grid-cols-[minmax(0,240px)_minmax(0,1fr)]">
              {/* 左列与技能页的头像位等宽：插件没有头像，这里放包摘要，保持两页的列节奏一致。 */}
              <div className="min-w-0">
                <div className="min-h-[92px] rounded-xl border border-border bg-muted/30 p-4">
                  <p className="text-xs font-medium text-muted-foreground">{t('plugin.submit.packageCard.title')}</p>
                  <p data-testid="plugin-package-card-name" className="mt-2 break-all text-sm font-medium">
                    {packageFile?.name ?? (sourceType === 'git' ? t('plugin.submit.packageCard.git') : t('plugin.submit.packageCard.empty'))}
                  </p>
                  <p data-testid="plugin-package-card-meta" className="mt-1 text-xs text-muted-foreground">
                    {previewReady && preview
                      ? `${formatBytes(preview.uncompressedBytes)} · ${preview.entryCount} ${t('plugin.submit.packageCard.entries')}`
                      : t('plugin.submit.packageCard.pending')}
                  </p>
                </div>
              </div>
              <div className="min-w-0 space-y-2">
                <Label htmlFor="plugin-display-name">{t('plugin.submit.displayName')}</Label>
                <Input
                  id="plugin-display-name"
                  aria-label={t('plugin.submit.displayName')}
                  value={displayName}
                  maxLength={200}
                  disabled={!previewReady || submitting}
                  placeholder={t('plugin.submit.displayNamePlaceholder')}
                  aria-describedby="plugin-display-name-help"
                  onChange={(event) => { displayNameEdited.current = true; setDisplayName(event.target.value) }}
                />
                <p id="plugin-display-name-help" className="text-xs leading-5 text-muted-foreground">
                  {t('plugin.submit.displayNameHelp')}
                </p>
                {previewReady && preview && (
                  <p data-testid="plugin-package-meta" className="break-all text-xs text-muted-foreground">
                    <code>{preview.packageName}</code> · {preview.version}
                  </p>
                )}
              </div>
            </div>
          </section>

          {/* DOM 顺序与技能页一致：窄屏（单列）时「发布设置」跟在「基本信息」后面，
              而不是被挤到页尾；宽屏仍由 lg:col-start-2 / row-start-1 放到右栏。 */}
          <PublishSettingsPanel
            namespace={namespace}
            visibility={visibility}
            onNamespaceChange={setNamespace}
            onVisibilityChange={value => setVisibility(value as PluginSubmissionVisibility)}
            namespaceFieldId="plugin-submit-namespace"
            visibilityFieldId="plugin-submit-visibility"
            namespaceLabelKey="plugin.submit.namespace.label"
            visibilityLabelKey="plugin.submit.visibility.label"
            attempted={attempted}
            namespaceDisabled={submitting}
            visibilityDisabled={submitting}
            showVisibilityHint
            headingId="plugin-submit-settings-heading"
            namespaceAnalyticsId="plugin.submit.namespace.interact"
            visibilityAnalyticsId="plugin.submit.visibility.interact"
          />

          <section
            aria-labelledby="plugin-presentation-heading"
            className="min-w-0 space-y-8 border-t pt-8 lg:col-start-1 lg:row-start-3"
          >
            <div className="space-y-2">
              <h2 id="plugin-presentation-heading" className="text-lg font-semibold">{t('publish.form.presentation')}</h2>
              <p className="text-sm leading-6 text-muted-foreground">{t('publish.form.presentationHelp')}</p>
            </div>
            <div className="space-y-3">
              <Label htmlFor="plugin-short-description">
                {t('publish.shortDescription')} <span className="text-destructive">*</span>
              </Label>
              <Textarea
                id="plugin-short-description"
                aria-label={t('publish.shortDescription')}
                aria-required
                value={shortDescription}
                maxLength={200}
                disabled={!previewReady || submitting}
                placeholder={t('plugin.submit.shortDescriptionPlaceholder')}
                className="min-h-[120px]"
                onChange={(event) => {
                  shortDescriptionEdited.current = true
                  setShortDescription(event.target.value)
                }}
              />
              <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
                <span>{t('plugin.submit.presentation.fromPackage')}</span>
                <span className="tabular-nums">{shortDescription.length} / 200</span>
              </div>
            </div>
            <div className="space-y-3">
              <div className="flex items-center justify-between gap-3">
                <h3 className="text-sm font-medium">
                  {t('publish.overview')} <span className="text-destructive">*</span>
                </h3>
                <Button
                  type="button"
                  variant="outline"
                  size="sm"
                  data-testid="plugin-edit-overview"
                  disabled={!previewReady || submitting}
                  onClick={() => setOverviewEditorOpen(true)}
                >
                  <Pencil className="mr-2 h-4 w-4" aria-hidden />
                  {t('publish.editOverview')}
                </Button>
              </div>
              <div className="rounded-xl border border-border bg-background p-5 sm:p-6">
                {overview.trim() ? (
                  <div className="max-h-80 overflow-hidden [mask-image:linear-gradient(black_85%,transparent)]">
                    <MarkdownRenderer content={overview} />
                  </div>
                ) : (
                  <div className="py-5">
                    <h4 className="font-medium">{t('publish.emptyOverview')}</h4>
                    <p className="mt-2 text-sm text-muted-foreground">{t('publish.emptyOverviewHelp')}</p>
                  </div>
                )}
              </div>
              <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
                <span>{t('plugin.submit.presentation.fromPackage')}</span>
                {overview.trim() && (
                  <button
                    type="button"
                    className="underline-offset-4 hover:underline focus-visible:underline"
                    disabled={submitting}
                    onClick={() => setViewOverview(true)}
                  >
                    {t('publish.source.view')}
                  </button>
                )}
              </div>
            </div>
          </section>
        </div>

        <footer data-testid="plugin-submit-footer" className="flex flex-wrap items-center justify-between gap-4 border-t pt-6">
          <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.action.nextHint')}</p>
          <Button
            id="plugin-submit-next"
            data-testid="plugin-submit-next"
            data-analytics-id="plugin.submit.request"
            className="w-full text-primary-foreground disabled:text-primary-foreground sm:w-auto sm:min-w-40"
            size="lg"
            onClick={handleNext}
            disabled={submitting || isPackaging || previewStatus === 'reading'}
          >
            {submitting ? t('plugin.submit.action.submitting') : t('plugin.submit.action.next')}
          </Button>
        </footer>
      </div>

      <PublishConfirmDialog
        open={confirmOpen}
        onOpenChange={setConfirmOpen}
        summary={confirmSummary}
        onConfirm={handleConfirmPublish}
        confirmAnalyticsId="plugin.submit.confirm"
        cancelAnalyticsId="plugin.submit.cancel"
        contentTestId="plugin-confirm-dialog"
        confirmButtonTestId="plugin-confirm-publish"
      />

      <PresentationEditor
        open={overviewEditorOpen}
        value={overview}
        maxLength={20000}
        onApply={(value) => {
          overviewEdited.current = true
          setOverview(value)
          setOverviewEditorOpen(false)
        }}
        onCancel={() => setOverviewEditorOpen(false)}
      />

      <Dialog open={viewOverview} onOpenChange={setViewOverview}>
        <DialogContent className="w-[min(calc(100vw-2rem),56rem)]"><DialogTitle>{t('publish.overview')}</DialogTitle><MarkdownRenderer content={overview} /></DialogContent>
      </Dialog>

      <ConfirmDialog
        open={warningOpen}
        onOpenChange={setWarningOpen}
        title={t('publish.warningConfirmTitle')}
        description={(
          <div className="space-y-3 text-left">
            <p>{t('publish.warningConfirmDescription')}</p>
            {preview && preview.warnings.length > 0 && (
              <ul className="list-disc space-y-1 pl-5">
                {preview.warnings.map(code => (
                  <li key={code}>{t(`plugin.submit.warning.${code}`, { defaultValue: code })}</li>
                ))}
              </ul>
            )}
          </div>
        )}
        confirmText={t('publish.warningConfirmContinue')}
        cancelText={t('publish.warningConfirmCancel')}
        onConfirm={() => { if (preview) void submit(preview.warnings) }}
      />
    </div>
  )
}
