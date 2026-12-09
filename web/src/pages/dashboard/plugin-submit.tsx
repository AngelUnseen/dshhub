/**
 * 插件发布页（design §10.2、§4.1、S25）。
 *
 * 版式与技能发布页 `/dashboard/publish` 对齐：整页不使用控制台左侧导航，
 * 页头标题 + 右侧返回入口，主体是「表单列 + 常驻发布设置右栏」，页脚只有一颗
 * 「下一步：确认」。差异只在字段：技能页传包文件后编辑展示内容，插件页选择来源，
 * 名称 / 版本 / README 由服务端在受理时解析。
 *
 * 本页只持有表单状态；「下一步：确认」仅打开 ConfirmSubmitDialog，不发起任何请求。
 * 只有弹窗的「确认发布」调用 `submitPlugin` 一次；回执本身带版本 ID 与状态，
 * 页面按回执展示，不再轮询版本状态（服务端已无 progress 端点，版本状态并入插件详情）。
 */

import { useRef, useState, type InputHTMLAttributes } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { packageFolderAsZip } from '@/features/publish/folder-zip'
import { ConfirmSubmitDialog, type ConfirmSubmitSummary } from '@/features/plugin/confirm-submit-dialog'
import { PluginPublishSettings } from '@/features/plugin/publish-settings'
import { PluginSubmitBackButton } from '@/features/plugin/submit-back-button'
import { resolvePluginError } from '@/features/plugin/plugin-error-codes'
import {
  describeSubmissionError,
  preflightGitRepository,
  submitPlugin,
  type PluginSubmissionAccepted,
  type PluginSubmissionErrorDescriptor,
  type PluginSubmitRequest,
  type PluginGitPreflightResult,
  type PluginSubmissionSourceType,
  type PluginSubmissionVisibility,
} from '@/features/plugin/plugin-submission-service'
import { DashboardPageHeader } from '@/shared/components/dashboard-page-header'
import { useMyNamespaces } from '@/shared/hooks/use-namespace-queries'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'

/** 浏览器目录选择的非标准属性；不是提交载荷字段。 */
const FOLDER_INPUT_PROPS = { webkitdirectory: '' } as unknown as InputHTMLAttributes<HTMLInputElement>

function readNamespacePrefill(search: unknown): string {
  if (typeof search !== 'object' || search === null || !('namespace' in search)) {
    return ''
  }
  const candidate = (search as { namespace?: unknown }).namespace
  return typeof candidate === 'string' ? candidate : ''
}

/** 发布页（T09 负责路由挂载；本组件不注册路由、不动技能发布页）。 */
export function PluginSubmitPage() {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const search = useSearch({ strict: false })
  const namespaces = useMyNamespaces()
  const spaces = namespaces.data ?? []

  const [sourceType, setSourceType] = useState<PluginSubmissionSourceType>('npm')
  const [packageName, setPackageName] = useState('')
  const [repositoryUrl, setRepositoryUrl] = useState('')
  const [packageFile, setPackageFile] = useState<File | null>(null)
  const [isPackaging, setIsPackaging] = useState(false)
  const [displayName, setDisplayName] = useState('')
  const [namespace, setNamespace] = useState(() => readNamespacePrefill(search))
  const [visibility, setVisibility] = useState<PluginSubmissionVisibility>('PUBLIC')
  const [attempted, setAttempted] = useState(false)
  const [confirmOpen, setConfirmOpen] = useState(false)
  const [submission, setSubmission] = useState<PluginSubmissionAccepted | null>(null)
  const [submitError, setSubmitError] = useState<PluginSubmissionErrorDescriptor | null>(null)
  const [gitPreflight, setGitPreflight] = useState<PluginGitPreflightResult | null>(null)
  const [gitPreflightRunning, setGitPreflightRunning] = useState(false)
  const displayNameEdited = useRef(false)

  const selectedNamespace = namespace || spaces[0]?.slug || ''
  const namespaceReady = selectedNamespace.length > 0

  const sourceValue = sourceType === 'npm'
    ? packageName.trim()
    : sourceType === 'git'
      ? repositoryUrl.trim()
      : packageFile?.name ?? ''
  // 四种来源一律可选：能否真正落地由服务端判定（如 PLUGIN_AUTH_UPLOAD_SOURCE_DISABLED），
  // 页面不再拿市场自检结果做来源级前置灰态。
  const canProceed = sourceValue.length > 0 && namespaceReady && !isPackaging

  const submitMutation = useMutation({
    mutationFn: submitPlugin,
    onSuccess: (accepted) => {
      setSubmitError(null)
      setSubmission(accepted)
      queryClient.invalidateQueries({ queryKey: ['plugins', 'inFlight'] })
    },
    onError: (cause) => {
      const descriptor = describeSubmissionError(cause)
      setSubmitError(descriptor)
      // 只记录机器可读的错误码，不打印请求体、Cookie 或本地化文案。
      console.error('Plugin submission failed', { errorCode: descriptor.errorCode })
    },
  })

  const request: PluginSubmitRequest = {
    namespace: selectedNamespace,
    visibility,
    sourceType,
    ...(sourceType === 'npm' ? { packageName: packageName.trim() } : {}),
    // UI 局部变量叫 repositoryUrl，HTTP 契约字段是 url。
    ...(sourceType === 'git' ? { url: repositoryUrl.trim() } : {}),
    ...(sourceType === 'zip' || sourceType === 'folder' ? { packageFile: packageFile ?? undefined } : {}),
  }

  const confirmSummary: ConfirmSubmitSummary = {
    displayName,
    namespace: selectedNamespace,
    packageName: sourceValue,
    visibility,
    version: null,
    summary: null,
  }

  const handleNext = () => {
    setAttempted(true)
    if (canProceed) {
      setConfirmOpen(true)
    }
  }

  const handleConfirm = () => {
    setConfirmOpen(false)
    if (canProceed) submitMutation.mutate(request)
  }

  const handleFolderSelection = async (files: FileList | null) => {
    if (!files || files.length === 0) {
      return
    }
    setIsPackaging(true)
    try {
      setPackageFile(await packageFolderAsZip(Array.from(files)))
    } finally {
      setIsPackaging(false)
    }
  }

  const parsedRows = [
    { label: t('plugin.submit.autoParsed.name'), value: sourceValue || t('plugin.submit.autoParsed.empty'), testId: 'plugin-autoparsed-name' },
    { label: t('plugin.submit.autoParsed.version'), value: t('plugin.submit.autoParsed.versionPending'), testId: 'plugin-autoparsed-version' },
    { label: t('plugin.submit.autoParsed.engines'), value: t('plugin.submit.autoParsed.pending'), testId: 'plugin-autoparsed-engines' },
    { label: t('plugin.submit.autoParsed.repository'), value: t('plugin.submit.autoParsed.pending'), testId: 'plugin-autoparsed-repository' },
    { label: t('plugin.submit.autoParsed.readme'), value: t('plugin.submit.autoParsed.pending'), testId: 'plugin-autoparsed-readme' },
    { label: t('plugin.submit.autoParsed.icon'), value: t('plugin.submit.autoParsed.pending'), testId: 'plugin-autoparsed-icon' },
  ]

  if (readNamespacePrefill(search) && namespaces.isSuccess
    && !spaces.some((space) => space.slug === selectedNamespace)) {
    return (
      <div className="mx-auto w-full max-w-[1200px] space-y-6 animate-fade-up">
        <p role="alert" className="rounded-lg border border-destructive/30 bg-destructive/5 p-4 text-sm text-destructive">
          {t('plugin.pages.spaceUnavailable')}
        </p>
        <PluginSubmitBackButton />
      </div>
    )
  }

  if (submission) {
    return (
      <div className="mx-auto w-full max-w-[1200px] space-y-8 animate-fade-up">
        <DashboardPageHeader
          title={t('plugin.submit.title')}
          subtitle={t('plugin.submit.subtitle')}
          actions={<PluginSubmitBackButton />}
        />
        <section aria-labelledby="plugin-submit-received-heading" className="rounded-xl bg-muted/40 p-5 sm:p-6">
          <h2 id="plugin-submit-received-heading" className="text-lg font-semibold">
            {t('plugin.submit.progress.title')}
          </h2>
          <p role="status" className="mt-3 text-sm font-medium">{t(`plugin.submit.progress.stage.${submission.status}`, { defaultValue: submission.status })}</p>
          <dl className="mt-4 grid gap-2 text-sm">
            <div className="flex gap-3"><dt className="text-muted-foreground">{t('plugin.submit.progress.versionId')}</dt><dd>{submission.versionId}</dd></div>
            <div className="flex gap-3"><dt className="text-muted-foreground">{t('plugin.submit.progress.status')}</dt><dd>{submission.status}</dd></div>
            <div className="flex gap-3"><dt className="text-muted-foreground">{t('plugin.submit.progress.pollAfter')}</dt><dd>{submission.pollAfterMs}</dd></div>
          </dl>
          <p className="mt-4 text-xs leading-5 text-muted-foreground">{t('plugin.submit.progress.receivedHint')}</p>
        </section>
      </div>
    )
  }

  return (
    <div className="mx-auto w-full max-w-[1200px] animate-fade-up">
      <div className="space-y-8">
        <DashboardPageHeader
          title={t('plugin.submit.title')}
          subtitle={t('plugin.submit.subtitle')}
          actions={<PluginSubmitBackButton />}
        />

        <div className="grid min-w-0 gap-x-10 gap-y-10 lg:grid-cols-[minmax(0,1fr)_344px]">
          <div className="min-w-0 space-y-8 lg:col-start-1 lg:row-start-1 lg:row-span-3">
            <section aria-labelledby="plugin-source-heading" className="min-w-0 space-y-4">
              <div className="space-y-2">
                <h2 id="plugin-source-heading" className="text-lg font-semibold">{t('plugin.submit.source.title')}</h2>
                <p className="text-sm leading-6 text-muted-foreground">{t('plugin.submit.source.help')}</p>
              </div>
              <Tabs value={sourceType} onValueChange={(value) => setSourceType(value as PluginSubmissionSourceType)}>
                <TabsList className="w-full flex-wrap gap-4">
                  <TabsTrigger value="npm">{t('plugin.submit.source.tab.npm')}</TabsTrigger>
                  <TabsTrigger value="git">{t('plugin.submit.source.tab.git')}</TabsTrigger>
                  <TabsTrigger value="zip">{t('plugin.submit.source.tab.zip')}</TabsTrigger>
                  <TabsTrigger value="folder">{t('plugin.submit.source.tab.folder')}</TabsTrigger>
                </TabsList>
                <TabsContent value="npm" className="space-y-2">
                  <Label htmlFor="plugin-source-npm-name">{t('plugin.submit.source.npm.name')}</Label>
                  <Input
                    id="plugin-source-npm-name"
                    aria-label={t('plugin.submit.source.npm.name')}
                    value={packageName}
                    maxLength={214}
                    aria-invalid={attempted && !packageName.trim()}
                    onChange={(event) => {
                      const value = event.target.value
                      setPackageName(value)
                      if (!displayNameEdited.current) {
                        setDisplayName(value.slice(0, 200))
                      }
                    }}
                  />
                  <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.source.npm.nameHint')}</p>
                </TabsContent>
                <TabsContent value="git" className="space-y-2">
                  <Label htmlFor="plugin-source-git-url">{t('plugin.submit.source.git.url')}</Label>
                  <Input
                    id="plugin-source-git-url"
                    aria-label={t('plugin.submit.source.git.url')}
                    value={repositoryUrl}
                    maxLength={1000}
                    aria-invalid={attempted && !repositoryUrl.trim()}
                    onChange={(event) => setRepositoryUrl(event.target.value)}
                  />
                  <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.source.git.urlHint')}</p>
                  <div className="flex flex-wrap items-center gap-3 pt-1">
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      data-testid="plugin-git-preflight"
                      disabled={!repositoryUrl.trim() || gitPreflightRunning}
                      onClick={() => {
                        setGitPreflightRunning(true)
                        setGitPreflight(null)
                        void preflightGitRepository(repositoryUrl.trim())
                          .then(setGitPreflight)
                          .catch((cause: unknown) => {
                            console.error('Plugin git preflight failed', cause)
                            setGitPreflight(null)
                          })
                          .finally(() => setGitPreflightRunning(false))
                      }}
                    >
                      {gitPreflightRunning
                        ? t('plugin.submit.source.git.preflightChecking')
                        : t('plugin.submit.source.git.preflight')}
                    </Button>
                    {gitPreflight && (
                      <p role="status" data-testid="plugin-git-preflight-result" className="text-xs text-muted-foreground">
                        {gitPreflight.ok
                          ? t('plugin.submit.source.git.preflightOk')
                          : t(resolvePluginError(gitPreflight.errorCode).i18nKey)}
                      </p>
                    )}
                  </div>
                </TabsContent>
                <TabsContent value="zip" className="space-y-2">
                  <Label htmlFor="plugin-source-zip-file">{t('plugin.submit.source.zip.drop')}</Label>
                  <Input
                    id="plugin-source-zip-file"
                    type="file"
                    accept=".zip,application/zip"
                    aria-label={t('plugin.submit.source.zip.drop')}
                    aria-invalid={attempted && !packageFile}
                    onChange={(event) => setPackageFile(event.target.files?.[0] ?? null)}
                  />
                  <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.source.zip.hint')}</p>
                </TabsContent>
                <TabsContent value="folder" className="space-y-2">
                  <Label htmlFor="plugin-source-folder-file">{t('plugin.submit.source.folder.drop')}</Label>
                  <Input
                    id="plugin-source-folder-file"
                    type="file"
                    multiple
                    {...FOLDER_INPUT_PROPS}
                    aria-label={t('plugin.submit.source.folder.drop')}
                    aria-invalid={attempted && !packageFile}
                    disabled={isPackaging}
                    onChange={(event) => { void handleFolderSelection(event.target.files) }}
                  />
                  <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.source.folder.hint')}</p>
                </TabsContent>
              </Tabs>
            </section>

            <section aria-labelledby="plugin-identity-heading" className="min-w-0 space-y-5 border-t pt-8">
              <h2 id="plugin-identity-heading" className="text-lg font-semibold">{t('publish.form.identity')}</h2>
              <div className="space-y-2">
                <Label htmlFor="plugin-display-name">{t('plugin.submit.displayName')}</Label>
                <Input
                  id="plugin-display-name"
                  aria-label={t('plugin.submit.displayName')}
                  value={displayName}
                  maxLength={200}
                  onChange={(event) => { displayNameEdited.current = true; setDisplayName(event.target.value) }}
                />
                <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.displayNameHelp')}</p>
              </div>

              <div className="space-y-3">
                <div className="space-y-1">
                  <h3 className="text-sm font-medium">{t('plugin.submit.autoParsed.title')}</h3>
                  <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.autoParsed.readonlyHint')}</p>
                </div>
                <dl className="rounded-xl border border-border bg-background p-5">
                  {parsedRows.map((row) => (
                    <div key={row.testId} data-testid={row.testId} className="grid grid-cols-[7rem_1fr] gap-3 border-b border-border/60 py-2 text-sm last:border-b-0">
                      <dt className="text-muted-foreground">{row.label}</dt>
                      <dd className="min-w-0 break-words">{row.value}</dd>
                    </div>
                  ))}
                </dl>
              </div>
            </section>
          </div>

          <PluginPublishSettings
            namespace={selectedNamespace}
            visibility={visibility}
            onNamespaceChange={setNamespace}
            onVisibilityChange={setVisibility}
            attempted={attempted}
          />
        </div>

        {submitError && (
          <p role="alert" className="text-sm text-destructive">{t(submitError.i18nKey)}</p>
        )}

        <footer data-testid="plugin-submit-footer" className="flex flex-wrap items-center justify-between gap-4 border-t pt-6">
          <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.action.nextHint')}</p>
          <Button
            data-testid="plugin-submit-next"
            className="w-full text-primary-foreground disabled:text-primary-foreground sm:w-auto sm:min-w-40"
            size="lg"
            onClick={handleNext}
            disabled={submitMutation.isPending}
          >
            {t('plugin.submit.action.next')}
          </Button>
        </footer>
      </div>

      <ConfirmSubmitDialog
        open={confirmOpen}
        onOpenChange={setConfirmOpen}
        summary={confirmSummary}
        onConfirm={handleConfirm}
      />
    </div>
  )
}
