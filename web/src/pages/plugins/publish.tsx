/**
 * 插件发布页（design §10.2、§4.1、S25）。
 *
 * 版式以技能发布页 `/dashboard/skills/publish` 为基准：
 * - 页头只有标题 + 副标题（没有返回、没有右侧动作）；
 * - 左列是三个独立 grid item：来源 / 基本信息 / 自动解析，`gap-y-10`，只有「自动解析」前有分隔线；
 * - 右栏 sticky「发布设置」与技能页共用 `PublishSettingsPanel`；
 * - 发布版本时页脚使用「下一步：确认」；无包更新时使用「保存头像」。
 *
 * 数据链路是两段式（决策定稿 §二），与技能发布页逐段对齐：
 * 1. 选完来源即 `POST /plugins/package-preview`（**不带空间**），拿回包内自带的六项默认值；
 * 2. 点「确认发布」才 `POST /plugins/{ns}/publish`，**重新携带同一份来源**，
 *    服务端重新解析后落库落对象——预检不留任何中间物。
 * 3. 需要确认的风险提示不随预检下发：publish 返回 `PLUGIN_PREVIEW_WARNINGS_UNCONFIRMED`
 *    时展示确认清单，用户确认后带 `confirmWarnings` 重发。
 *
 * 页面不再调用 `/plugins/submissions` 与 `/plugins/git/preflight`——这两个端点在服务端不存在。
 */

import { useEffect, useRef, useState } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import type { components } from '@/api/generated/schema'
import { stripMarkdownFrontmatter } from '@/features/skill/markdown-frontmatter'
import { useNavigate, useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { Pencil, RotateCcw } from 'lucide-react'
import { packageFolderAsZip } from '@/features/publish/folder-zip'
import { UploadZone } from '@/features/publish/upload-zone'
import { PublishSettingsPanel } from '@/features/publish/publish-settings-panel'
import { PublishConfirmDialog, type PublishConfirmSummary } from '@/features/publish/publish-confirm-dialog'
import { PresentationEditor } from '@/features/publish/presentation-editor'
import type { PresentationSource } from '@/features/publish/presentation-source'
import { MarkdownRenderer } from '@/features/skill/markdown-renderer'
import { KEEP_AVATAR, SkillAvatarEditor, type AvatarEdit } from '@/features/skill/skill-avatar-editor'
import { ApiError, fetchJson, WEB_API_PREFIX, pluginAvatarApi } from '@/api/client'
import {
  classifyPluginSubmitFailure,
  PluginSubmitResult,
  type PluginSubmissionSnapshot,
  type PluginSubmitState,
} from '@/features/plugin/plugin-submit-result'
import { pluginSlugFromPackageName } from '@/features/plugin/plugin-slug'
import {
  describeSubmissionError,
  previewPlugin,
  publishPlugin,
  warningCodesOf,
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
  return typeof candidate === 'string' ? candidate.trim() : ''
}

function readStringPrefill(search: unknown, key: string): string {
  if (typeof search !== 'object' || search === null || !(key in search)) {
    return ''
  }
  const candidate = (search as Record<string, unknown>)[key]
  return typeof candidate === 'string' ? candidate.trim() : ''
}

/** 深链带来的可见范围只在三个历史取值内生效，其他值一律回落 PUBLIC。 */
function readVisibilityPrefill(search: unknown): PluginSubmissionVisibility {
  const candidate = readStringPrefill(search, 'visibility').toUpperCase()
  return candidate === 'PRIVATE' || candidate === 'NAMESPACE_ONLY' ? candidate : 'PUBLIC'
}

/** 发布页（T09 负责路由挂载；本组件不注册路由）。 */
export function PluginPublishPage() {
  const search = useSearch({ strict: false })
  return <PluginPublishForm key={`${readNamespacePrefill(search)}/${readStringPrefill(search, 'updatePlugin')}`} />
}

function PluginPublishForm() {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const search = useSearch({ strict: false })
  const namespaces = useMyNamespaces()
  const spaces = namespaces.data ?? []
  const prefill = readNamespacePrefill(search)
  // 与技能侧 `updateSkill` 同一套口径：带 `updatePlugin` 就是"更新这个插件"，
  // 上传包发布新版本；不传包时可以独立保存或删除头像。
  const updateSlug = readStringPrefill(search, 'updatePlugin')
  const isUpdate = updateSlug.length > 0
  const updateName = readStringPrefill(search, 'updateName') || updateSlug
  const target = useQuery({
    queryKey: ['plugins', 'detail', prefill, updateSlug, 'publish'],
    queryFn: ({ signal }) => fetchJson<components['schemas']['PluginDetailResponse']>(
      `${WEB_API_PREFIX}/plugins/${encodeURIComponent(prefill)}/${encodeURIComponent(updateSlug)}`, { signal }),
    enabled: isUpdate && !!prefill,
    retry: false,
  })
  const ownerReadOnly = target.data?.ownerReadOnly === true

  const [sourceType, setSourceType] = useState<PluginSubmissionSourceType>('zip')
  const [gitUrl, setGitUrl] = useState('')
  const [packageFile, setPackageFile] = useState<File | null>(null)
  const [isPackaging, setIsPackaging] = useState(false)
  const [preview, setPreview] = useState<PluginPreviewResult | null>(null)
  const [previewStatus, setPreviewStatus] = useState<'idle' | 'reading' | 'ready' | 'error'>('idle')
  const [previewError, setPreviewError] = useState<string | undefined>(undefined)
  // 更新模式不预填展示名：插件侧的展示名以新包 package.json 为准，预填会把旧名字当成
  // 显式覆盖一起提交（服务端会照收），等于阻止作者在新版本里改名。旧名字只作占位提示。
  const [displayName, setDisplayName] = useState('')
  // 简介与概览都是「包内默认值 / 作者自定义」二选一：值分开存，展示时按来源取，
  // 与技能发布页同一套口径（`presentation-source`）。换包不冲掉自定义内容。
  const [shortDescription, setShortDescription] = useState('')
  const [overview, setOverview] = useState('')
  const [shortSource, setShortSource] = useState<PresentationSource>('package')
  const [overviewSource, setOverviewSource] = useState<PresentationSource>('package')
  const [overviewEditorOpen, setOverviewEditorOpen] = useState(false)
  const [viewOverview, setViewOverview] = useState(false)
  const [restoreField, setRestoreField] = useState<'short' | 'overview' | null>(null)
  const [namespace, setNamespace] = useState(prefill)
  const [visibility, setVisibility] = useState<PluginSubmissionVisibility>(readVisibilityPrefill(search))
  /** 选填头像：暂存完成前不允许下一步（与技能发布页同一条门控）。 */
  const [avatarEdit, setAvatarEdit] = useState<AvatarEdit>(KEEP_AVATAR)
  const [attempted, setAttempted] = useState(false)
  const [confirmOpen, setConfirmOpen] = useState(false)
  const [warningOpen, setWarningOpen] = useState(false)
  /** 服务端在 publish 阶段下发的待确认提示码；确认后原样回传。 */
  const [precheckWarnings, setPrecheckWarnings] = useState<string[]>([])
  const [submission, setSubmission] = useState<PluginSubmitState | null>(null)
  const [submitting, setSubmitting] = useState(false)
  const requestPending = useRef(false)
  const displayNameEdited = useRef(false)
  const sourceTouched = useRef({ short: false, overview: false })
  const editorOriginal = useRef('')
  const restoredFocus = useRef<string | null>(null)
  const restoreOpener = useRef<HTMLButtonElement | null>(null)
  const historyInitialized = useRef(false)
  const history = useQuery({
    queryKey: ['plugins', 'presentation', prefill, updateSlug, target.data?.publishedVersion?.version],
    queryFn: ({ signal }) => fetchJson<components['schemas']['PluginPresentationResponse']>(
      `${WEB_API_PREFIX}/plugins/${encodeURIComponent(prefill)}/${encodeURIComponent(updateSlug)}/versions/${encodeURIComponent(target.data!.publishedVersion!.version!)}/presentation`, { signal }),
    enabled: isUpdate && !!target.data?.publishedVersion?.version,
    retry: false,
  })
  const readingHistory = !!target.data?.publishedVersion?.version && history.isPending
  const historyFailed = !!target.data?.publishedVersion?.version && history.isError
  const visibilityPrefill = readVisibilityPrefill(search)
  useEffect(() => { setVisibility(visibilityPrefill); setAvatarEdit(KEEP_AVATAR) }, [visibilityPrefill])
  useEffect(() => {
    if (!history.data || historyInitialized.current) return
    historyInitialized.current = true
    // 上一版留下的是「作者写过的内容」，不是包内默认值：要按自定义来源回填，
    // 否则换包时会被新包文案冲掉（与技能侧 `publishedOverrides` 同口径）。
    if (!sourceTouched.current.short && history.data.shortDescription != null) {
      setShortDescription(history.data.shortDescription)
      setShortSource('custom')
    }
    if (!sourceTouched.current.overview && history.data.overview != null) {
      setOverview(history.data.overview)
      setOverviewSource('custom')
    }
  }, [history.data])
  useEffect(() => {
    if (ownerReadOnly) { setOverviewEditorOpen(false); setConfirmOpen(false); setWarningOpen(false); setRestoreField(null); setViewOverview(false) }
  }, [ownerReadOnly])
  /** 解析与打包都是异步的；换文件后旧响应必须丢弃，否则会把上一个包的坐标写进表单。 */
  const generation = useRef(0)

  const sourceValue = sourceType === 'zip' ? packageFile?.name ?? '' : gitUrl.trim()
  const previewReady = previewStatus === 'ready' && preview !== null
  /**
   * 预检随包带回「这次发布要不要在服务端构建」。
   *
   * `true` 表示上传的是源码树（package.json + lockfile），最终分发的是构建产物而不是这些字节；
   * 缺省（旧服务端）按「不构建」处理，也就是改造前的行为。两种情况的说法必须分开：
   * 作者有权在点「发布」之前就知道上架的到底是不是自己上传的文件。
   */
  const buildRequired = preview?.buildRequired === true
  /**
   * 包内自带的简介 / 概览：服务端已经把概览按「`dsh.overview` → 根目录 README 正文」回落过了
   * （Git 来源的包在浏览器里拿不到 README，回落只能由服务端做），所以这里直接取字段。
   */
  const packageShortDescription = preview?.shortDescription ?? preview?.description ?? ''
  const packageOverview = preview?.overview ?? ''
  const previewShortDescription = shortSource === 'custom' ? shortDescription : packageShortDescription
  const previewOverview = overviewSource === 'custom' ? overview : packageOverview
  /** 正在解析包体时概览还不可知：与技能页同一条「读取中」表达，不要先甩一个空态出来。 */
  const readingOverview = overviewSource === 'package' && (previewStatus === 'reading' || isPackaging)
  const overviewPreviewFailed = overviewSource === 'package' && previewStatus === 'error'
  const targetMismatch = isUpdate && preview !== null && (
    pluginSlugFromPackageName(preview.name) !== updateSlug
    || (!!target.data?.packageName && target.data.packageName !== preview.name))
  const shortInvalid = !previewShortDescription.trim() || previewShortDescription.length > 200
  const overviewInvalid = !stripMarkdownFrontmatter(previewOverview).trim() || previewOverview.length > 20000
  const targetUnavailable = isUpdate && (!target.isSuccess || ownerReadOnly)
  const avatarOnly = isUpdate && !sourceValue
  const canSaveAvatar = isUpdate && !targetUnavailable && avatarEdit.ready && avatarEdit.action !== 'KEEP' && !submitting
  // 深链带来的空间不在我的可写列表里：提示一次，并且不允许继续（否则只会在 publish 拿到 403）。
  const spaceUnavailable = prefill.length > 0 && namespaces.isSuccess
    && !spaces.some(space => space.slug === namespace)
  const canProceed = sourceValue.length > 0 && previewReady && namespace.length > 0
    && !spaceUnavailable && !isPackaging && !submitting && avatarEdit.ready
    && displayName.trim().length <= 200 && !readingHistory && !historyFailed
    && !shortInvalid && !overviewInvalid && !targetMismatch && !targetUnavailable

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
      // 展示名在包内是唯一来源，用户改过就不再覆盖；简介与概览按来源取值，
      // 自定义内容留在 state 里等用户决定要不要恢复包内默认，因此这里不清空。
      if (!displayNameEdited.current) setDisplayName(result.displayName ?? result.name)
    } catch (cause) {
      if (current !== generation.current) return
      const descriptor = describeSubmissionError(cause)
      setPreviewStatus('error')
      // 读包失败：有服务端原文就用它——「缺 package.json / JSON 语法错 / 缺入口文件」
      // 正是靠这句话区分开的（`PLUGIN_PACKAGE_BUILD_REQUIRED` 的原因也逐包不同）。
      // 没有原文时用码表文案，再退回通用提示。分类仍然只看 errorCode（S22）。
      setPreviewError(descriptor.upstreamMessage
        || t(descriptor.known ? descriptor.i18nKey : 'plugin.submit.preview.failed'))
      // 只记录机器可读的错误码，不打印请求体、Cookie 或本地化文案。
      console.error('Plugin preview failed', { errorCode: descriptor.errorCode })
    }
  }

  const handleFileSelect = (file: File) => {
    setIsPackaging(false)
    setPackageFile(file)
    void runPreview({ kind: 'zip', file })
  }

  const handleFolderSelect = async (files: File[]) => {
    const current = ++generation.current
    setIsPackaging(true)
    setPreview(null)
    setPreviewStatus('idle')
    setPreviewError(undefined)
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
    setIsPackaging(false)
    setPackageFile(null)
    setPreview(null)
    setPreviewStatus('idle')
    setPreviewError(undefined)
    if (!displayNameEdited.current) setDisplayName('')
    // 移除的是「包」，不是作者写过的内容：自定义来源保持原样（技能页同一条口径）。
    if (shortSource === 'package') setShortDescription('')
    if (overviewSource === 'package') setOverview('')
  }

  const handleSourceChange = (value: string) => {
    generation.current += 1
    setIsPackaging(false)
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
    if (requestPending.current || !canProceed || !preview) return
    requestPending.current = true
    setWarningOpen(false)
    setConfirmOpen(false)
    setSubmitting(true)
    setSubmission({ kind: 'submitting', label: displayName, version: preview.version })
    try {
      const result = await publishPlugin({
        namespace,
        sourceType,
        packageFile,
        gitUrl: gitUrl.trim(),
        visibility,
        confirmWarnings,
        displayName,
        // 只提交作者真正改过的两项：留空表示沿用包内（含 README 回落），不是清空。
        shortDescription: shortSource === 'custom' ? shortDescription : undefined,
        overview: overviewSource === 'custom' ? overview : undefined,
        expectedSlug: isUpdate ? updateSlug : undefined,
        expectedPackageName: isUpdate ? target.data?.packageName : undefined,
        avatarAction: avatarEdit.action,
        avatarUploadId: avatarEdit.action === 'REPLACE' ? avatarEdit.uploadId : undefined,
      })
      setSubmission({
        kind: 'accepted',
        result,
        // 受理响应只回 versionId/status/pollAfterMs/guidance，坐标只能取提交前的冻结值。
        submitted: { namespace, packageName: preview.name, version: preview.version },
        hadPublishedVersion: !!target.data?.publishedVersion,
      })
      void queryClient.invalidateQueries({ queryKey: ['plugins'] })
    } catch (cause) {
      // 与技能侧同一条分类口径：版本冲突 / 网络未知 / 鉴权 / 输入 / 其它，判定只看错误码与状态码。
      const failure = classifyPluginSubmitFailure(cause, { version: preview.version })
      // 提示码漏确认是「需要用户点一次确认」的协议分支，不是失败：撤下提交中态，弹清单后重发。
      if (!failure) {
        setSubmission(null)
        setPrecheckWarnings(warningCodesOf(describeSubmissionError(cause).details))
        setWarningOpen(true)
        return
      }
      setSubmission(failure)
      // 与技能侧同口径：有码走码表，没码就把服务端原文给出来（标题 + 描述两行）。
      if (failure.kind === 'error') {
        const title = t(`plugin.submit.result.error.${failure.reason}.title`)
        if (failure.descriptor.upstreamMessage) toast.error(title, failure.descriptor.upstreamMessage)
        else toast.error(title, t(failure.descriptor.i18nKey))
      }
      console.error('Plugin publish failed', {
        kind: failure.kind,
        errorCode: failure.kind === 'error' ? failure.descriptor.errorCode : null,
      })
    } finally {
      requestPending.current = false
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
    { id: 'plugin-short-description', invalid: shortInvalid, label: 'publish.shortDescription' },
    { id: 'plugin-overview-label', invalid: overviewInvalid, label: 'publish.overview' },
  ].filter(field => field.invalid)

  const handleNext = () => {
    if (avatarOnly && canSaveAvatar) {
      void saveAvatar()
      return
    }
    setAttempted(true)
    if (canProceed) {
      setConfirmOpen(true)
      return
    }
    focusField(missingFields[0]?.id ?? 'plugin-form-heading')
  }

  const saveAvatar = async () => {
    if (requestPending.current || !canSaveAvatar) return
    requestPending.current = true
    setSubmitting(true)
    try {
      if (avatarEdit.action === 'REMOVE') await pluginAvatarApi.delete(namespace, updateSlug)
      else await pluginAvatarApi.submit(namespace, updateSlug, avatarEdit.uploadId!)
      await queryClient.invalidateQueries({ queryKey: ['plugins'], refetchType: 'all' })
      toast.success(t('publish.avatarSaved'))
      void navigate({ to: '/dashboard/plugins' })
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 403) await queryClient.invalidateQueries({ queryKey: ['plugins'] })
      const descriptor = describeSubmissionError(cause)
      toast.error(t(descriptor.i18nKey), descriptor.upstreamMessage)
    } finally {
      requestPending.current = false
      setSubmitting(false)
    }
  }

  const handleConfirmPublish = () => {
    if (!canProceed || !preview) return
    // 与技能页同一条节奏：先受理，服务端按需下发待确认提示，确认后再带码重发。
    void submit([])
  }

  const confirmSummary: PublishConfirmSummary = {
    displayName,
    namespace,
    // 弹窗拼的是 `@ns/<包名主体>@version`；插件的站内身份是派生 slug（与回执、列表、审核页一致），
    // 因此这里传 slug 而不是带 scope 的 npm 包名，避免同一个包在确认页和回执里出现两种写法。
    packageName: preview ? pluginSlugFromPackageName(preview.name) || preview.name : '',
    visibility,
    version: preview?.version ?? null,
    // 必须取「按来源解析后的值」：作者未自定义时，简短描述来自包内（含预览回落），
    // state `shortDescription` 此时是空串，直接用它会让确认弹窗少一行。
    shortDescription: previewShortDescription.trim() ? previewShortDescription : null,
    namespaceType: spaces.find(space => space.slug === namespace)?.type,
  }

  /** 「查看本次版本」：与技能侧一样不按状态设限，未上架的版本由作者本人可见。 */
  const openSubmissionDetail = (submitted: PluginSubmissionSnapshot) => {
    const slug = pluginSlugFromPackageName(submitted.packageName)
    if (!slug) {
      void navigate({ to: '/dashboard/plugins' })
      return
    }
    void navigate({ to: '/plugins/$namespace/$slug', params: { namespace: submitted.namespace, slug }, search: { version: submitted.version } })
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
          onReplacePackage={() => {
            setSubmission(null)
            requestAnimationFrame(() => focusField('plugin-source-section'))
          }}
          onViewMyPlugins={() => { void navigate({ to: '/dashboard/plugins' }) }}
          onViewSubmission={openSubmissionDetail}
        />
      )}
      <div hidden={!!submission} inert={!!submission} className="space-y-8">
        <div id="plugin-form-heading" tabIndex={-1}>
          <DashboardPageHeader
            title={t(isUpdate ? 'plugin.submit.updateTitle' : 'plugin.submit.title')}
            subtitle={t(isUpdate ? 'plugin.submit.updateSubtitle' : 'plugin.submit.subtitle')}
          />
        </div>

        {isUpdate && target.isPending && <p role="status">{t('plugin.submit.loadingTarget')}</p>}
        {isUpdate && target.isError && <div role="alert" className="flex items-center gap-3 rounded-lg border p-4">
          <p>{t('plugin.submit.targetUnavailable')}</p>
          <Button variant="outline" onClick={() => { void target.refetch() }}>{t('publish.retryPackagePreview')}</Button>
        </div>}
        {ownerReadOnly && <p role="status" className="rounded-lg border bg-muted/20 p-3 text-sm text-muted-foreground">{t('mySkills.ownerReadOnly')}</p>}
        {targetMismatch && <p role="alert" className="text-sm text-destructive">{t('plugin.submit.targetMismatch', { name: target.data?.packageName || updateName })}</p>}

        {historyFailed && <div role="alert" className="flex items-center gap-3 rounded-lg border p-4"><p>{t('publish.source.historyUnavailable')}</p><Button variant="outline" onClick={() => { void history.refetch() }}>{t('publish.retryPackagePreview')}</Button></div>}
        {spaceUnavailable && (
          <p role="alert" className="rounded-lg border border-destructive/30 bg-destructive/5 p-4 text-sm text-destructive">
            {t('plugin.pages.spaceUnavailable')}
          </p>
        )}

        {attempted && !avatarOnly && missingFields.length > 0 && (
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
            {isUpdate && <p className="text-sm text-muted-foreground">{t('publish.optionalPackage')}</p>}
            <Tabs value={sourceType} onValueChange={handleSourceChange}>
              <TabsList className="mb-3 w-full flex-wrap gap-4">
                <TabsTrigger value="git" disabled={submitting || ownerReadOnly}>{t('plugin.submit.source.tab.git')}</TabsTrigger>
                <TabsTrigger value="zip" disabled={submitting || ownerReadOnly}>{t('plugin.submit.source.tab.package')}</TabsTrigger>
              </TabsList>

              <TabsContent value="git" className="space-y-2">
                <Label htmlFor="plugin-source-git-url">{t('plugin.submit.source.git.url')}</Label>
                <Input
                  id="plugin-source-git-url"
                  aria-label={t('plugin.submit.source.git.url')}
                  value={gitUrl}
                  maxLength={1000}
                  disabled={submitting || ownerReadOnly}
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
                    disabled={!gitUrl.trim() || previewStatus === 'reading' || submitting || ownerReadOnly}
                    onClick={() => { void runPreview({ kind: 'git', url: gitUrl.trim() }) }}
                  >
                    {previewStatus === 'reading'
                      ? t('plugin.submit.source.git.resolving')
                      : t('plugin.submit.source.git.resolve')}
                  </Button>
                  {previewStatus === 'ready' && preview && (
                    <p role="status" data-testid="plugin-git-resolve-result" className="text-xs text-muted-foreground">
                      {t('plugin.submit.source.git.parsed', { name: preview.name, version: preview.version })}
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
                  disabled={submitting || ownerReadOnly}
                />
                {!packageFile && previewError && <p role="alert" className="text-sm text-destructive">{previewError}</p>}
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
            {/* 构建提示放在两个来源共用的位置：git 与 zip 走同一个预检、同一套判定，
                写进各自的 tab 里必然出现两份互相漂移的说法。 */}
            {previewReady && preview && (
              <div
                role="status"
                data-testid="plugin-build-hint"
                data-build-required={buildRequired ? 'true' : 'false'}
                className="rounded-lg border border-border bg-muted/30 p-3 text-xs leading-5 text-muted-foreground"
              >
                <p className="font-medium text-foreground">
                  {t(buildRequired ? 'plugin.submit.build.required.title' : 'plugin.submit.build.direct.title')}
                </p>
                <p className="mt-1">
                  {t(buildRequired
                    ? 'plugin.submit.build.required.description'
                    : 'plugin.submit.build.direct.description')}
                </p>
              </div>
            )}
          </section>

          <section aria-labelledby="plugin-identity-heading" className="min-w-0 space-y-5 lg:col-start-1 lg:row-start-2">
            <h2 id="plugin-identity-heading" className="text-lg font-semibold">{t('publish.form.identity')}</h2>
            <div className="grid min-w-0 gap-6 sm:grid-cols-[minmax(0,240px)_minmax(0,1fr)]">
              {/* 左列与技能页同位置同宽：只有可选头像，包信息由上方来源区与右侧显示名承载。 */}
              <div className="min-w-0 space-y-3">
                <SkillAvatarEditor
                  variant="plugin"
                  stageUpload={pluginAvatarApi.stage}
                  name={displayName || target.data?.displayName || updateName || preview?.name || ''}
                  currentUrl={target.data?.avatarUrl}
                  canRemove={isUpdate}
                  disabled={submitting || targetUnavailable}
                  onChange={setAvatarEdit}
                />
              </div>
              <div className="min-w-0 space-y-2">
                <Label htmlFor="plugin-display-name">{t('plugin.submit.displayName')}</Label>
                <Input
                  id="plugin-display-name"
                  aria-label={t('plugin.submit.displayName')}
                  value={displayName}
                  maxLength={200}
                  disabled={!previewReady || submitting || ownerReadOnly}
                  placeholder={isUpdate ? t('plugin.submit.updateNamePlaceholder', { name: updateName }) : t('plugin.submit.displayNamePlaceholder')}
                  aria-describedby="plugin-display-name-help"
                  onChange={(event) => { displayNameEdited.current = true; setDisplayName(event.target.value) }}
                />
                <p id="plugin-display-name-help" className="text-xs leading-5 text-muted-foreground">
                  {t('plugin.submit.displayNameHelp')}
                </p>
                {previewReady && preview && (
                  <p data-testid="plugin-package-meta" className="break-all text-xs text-muted-foreground">
                    <code>{preview.name}</code> · {preview.version}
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
            // 与技能更新同口径：更新既有插件时命名空间锁死，改空间等于换个插件发布。
            namespaceDisabled={isUpdate || submitting || ownerReadOnly}
            visibilityDisabled={submitting || ownerReadOnly || avatarOnly}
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
                value={previewShortDescription}
                maxLength={200}
                disabled={submitting || ownerReadOnly}
                aria-invalid={attempted && shortInvalid}
                aria-describedby={shortInvalid && previewReady ? 'plugin-short-description-error' : undefined}
                placeholder={t('plugin.submit.shortDescriptionPlaceholder')}
                className="min-h-[120px]"
                onChange={(event) => {
                  // 首帧由包内值撑起来的 textarea 会先回调一次同值 change：那不是编辑。
                  if (event.target.value === previewShortDescription) return
                  sourceTouched.current.short = true
                  setShortDescription(event.target.value)
                  setShortSource('custom')
                }}
              />
              <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
                <span>{t(shortSource === 'custom' ? 'publish.form.customized' : 'publish.form.packageContent')}</span>
                {shortSource === 'custom' && <button type="button" className="underline-offset-4 hover:underline" disabled={!previewReady || submitting || ownerReadOnly} onClick={event => { restoreOpener.current = event.currentTarget; setRestoreField('short') }}><RotateCcw aria-hidden className="mr-1 inline h-3 w-3" />{t('publish.form.restore')}</button>}
                <span className="tabular-nums">{previewShortDescription.length} / 200</span>
              </div>
              {shortInvalid && previewReady && <p id="plugin-short-description-error" role={attempted ? 'alert' : 'status'} className={attempted ? 'text-sm text-destructive' : 'text-sm text-amber-700 dark:text-amber-400'}>{t('publish.source.shortRequired')}</p>}
            </div>
            <div className="space-y-3">
              <div className="flex items-center justify-between gap-3">
                <h3 id="plugin-overview-label" tabIndex={-1} className="text-sm font-medium scroll-mt-24">
                  {t('publish.overview')} <span className="text-destructive">*</span>
                </h3>
                <Button
                  type="button"
                  variant="outline"
                  size="sm"
                  data-testid="plugin-edit-overview"
                  disabled={submitting || ownerReadOnly || readingHistory || readingOverview}
                  onClick={() => { editorOriginal.current = previewOverview; setOverviewEditorOpen(true) }}
                >
                  <Pencil className="mr-2 h-4 w-4" aria-hidden />
                  {t('publish.editOverview')}
                </Button>
              </div>
              <div className="rounded-xl border border-border bg-background p-5 sm:p-6" aria-labelledby="plugin-overview-label" aria-describedby={overviewInvalid && previewReady ? 'plugin-overview-error' : undefined}>
                {readingOverview ? (
                  <p role="status" className="py-5 text-sm text-muted-foreground">{t('publish.readingOverview')}</p>
                ) : overviewPreviewFailed ? (
                  <p role="status" className="py-5 text-sm text-muted-foreground">{t('publish.overviewPreviewUnavailable')}</p>
                ) : previewOverview.trim() ? (
                  <div className="max-h-80 overflow-hidden [mask-image:linear-gradient(black_85%,transparent)]">
                    <MarkdownRenderer content={previewOverview} />
                  </div>
                ) : (
                  <div className="py-5">
                    <h4 className="font-medium">{t('publish.emptyOverview')}</h4>
                    <p className="mt-2 text-sm text-muted-foreground">{t('publish.emptyOverviewHelp')}</p>
                  </div>
                )}
              </div>
              <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
                <span>{t(overviewSource === 'custom' ? 'publish.form.customized' : 'publish.form.packageContent')}</span>
                {overviewSource === 'custom' && <button type="button" className="underline-offset-4 hover:underline" disabled={!previewReady || submitting || ownerReadOnly} onClick={event => { restoreOpener.current = event.currentTarget; setRestoreField('overview') }}><RotateCcw aria-hidden className="mr-1 inline h-3 w-3" />{t('publish.form.restore')}</button>}
                {previewOverview.trim() && (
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
              {overviewInvalid && previewReady && <p id="plugin-overview-error" role={attempted ? 'alert' : 'status'} className={attempted ? 'text-sm text-destructive' : 'text-sm text-amber-700 dark:text-amber-400'}>{t('publish.source.overviewRequired')}</p>}
              {overviewPreviewFailed && <Button type="button" variant="outline" size="sm" disabled={submitting || ownerReadOnly} onClick={retryPreview}>{t('publish.retryPackagePreview')}</Button>}
            </div>
          </section>
        </div>

        <footer data-testid="plugin-submit-footer" className="flex flex-wrap items-center justify-between gap-4 border-t pt-6">
          <p className="text-xs leading-5 text-muted-foreground">{t('publish.form.confirmHelp')}</p>
          <Button
            id="plugin-submit-next"
            data-testid="plugin-submit-next"
            data-analytics-id={avatarOnly ? 'plugin.avatar.save' : 'plugin.submit.request'}
            className="w-full text-primary-foreground disabled:text-primary-foreground sm:w-auto sm:min-w-40"
            size="lg"
            onClick={handleNext}
            disabled={submitting || ownerReadOnly || targetUnavailable || isPackaging || previewStatus === 'reading' || (!avatarOnly && readingHistory) || !avatarEdit.ready || (avatarOnly && !canSaveAvatar)}
          >
            {submitting ? t('plugin.submit.action.submitting') : t(avatarOnly ? 'publish.saveAvatar' : 'plugin.submit.action.next')}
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

      <ConfirmDialog
        open={restoreField !== null}
        onOpenChange={open => { if (!open) setRestoreField(null) }}
        title={t('publish.form.restoreTitle', { field: t(restoreField === 'short' ? 'publish.shortDescription' : 'publish.overview') })}
        description={t('publish.form.restoreDescription')}
        confirmText={t('publish.form.restore')}
        cancelText={t('dialog.cancel')}
        onCloseAutoFocus={event => {
          event.preventDefault()
          const id = restoredFocus.current
          const opener = restoreOpener.current
          restoredFocus.current = null
          restoreOpener.current = null
          requestAnimationFrame(() => { if (id) focusField(id); else if (opener?.isConnected && !opener.disabled) opener.focus(); else focusField('plugin-form-heading') })
        }}
        onConfirm={() => {
          if (!previewReady || submitting || ownerReadOnly || !preview) return
          sourceTouched.current[restoreField === 'short' ? 'short' : 'overview'] = true
          restoredFocus.current = restoreField === 'short' ? 'plugin-short-description' : 'plugin-overview-label'
          // 恢复 = 把来源切回包内，展示值随之重新派生（包内没有再回落到空态），
          // 所以不再需要把包内值抄回 state。
          if (restoreField === 'short') {
            setShortSource('package')
            setShortDescription('')
          } else {
            setOverviewSource('package')
            setOverview('')
          }
          setRestoreField(null)
        }}
      />

      <PresentationEditor
        open={overviewEditorOpen}
        value={editorOriginal.current}
        maxLength={20000}
        onApply={(value) => {
          if (ownerReadOnly || submitting) { setOverviewEditorOpen(false); return }
          // 编辑器里开局看到的是当前展示值（可能是 README 回落），改完才算「自定义」。
          if (value !== editorOriginal.current) {
            sourceTouched.current.overview = true
            setOverview(value)
            setOverviewSource('custom')
          }
          setOverviewEditorOpen(false)
        }}
        onCancel={() => setOverviewEditorOpen(false)}
      />

      <Dialog open={viewOverview} onOpenChange={setViewOverview}>
        <DialogContent className="w-[min(calc(100vw-2rem),56rem)]"><DialogTitle>{t('publish.overview')}</DialogTitle><MarkdownRenderer content={previewOverview} /></DialogContent>
      </Dialog>

      <ConfirmDialog
        open={warningOpen}
        onOpenChange={setWarningOpen}
        title={t('publish.warningConfirmTitle')}
        description={(
          <div className="space-y-3 text-left">
            <p>{t('publish.warningConfirmDescription')}</p>
            {precheckWarnings.length > 0 && (
              <ul className="list-disc space-y-1 pl-5">
                {precheckWarnings.map(code => (
                  <li key={code}>{t(`plugin.submit.warning.${code}`, { defaultValue: code })}</li>
                ))}
              </ul>
            )}
          </div>
        )}
        confirmText={t('publish.warningConfirmContinue')}
        cancelText={t('publish.warningConfirmCancel')}
        onConfirm={() => { void submit(precheckWarnings) }}
      />
    </div>
  )
}
