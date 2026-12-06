/**
 * 插件提交页第一步（design §10.2、§4.1、S25）。
 *
 * 本页只持有表单状态；「下一步：确认」仅打开 ConfirmSubmitDialog，不发起任何请求。
 * 只有弹窗的「确认发布」调用 `submitPlugin` 一次；成功后按返回的版本 ID 查询真实进度。
 */

import { useRef, useState, type InputHTMLAttributes } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useSearch } from '@tanstack/react-router'
import { useTranslation } from 'react-i18next'
import { packageFolderAsZip } from '@/features/publish/folder-zip'
import { ConfirmSubmitDialog, type ConfirmSubmitSummary } from '@/features/plugin/confirm-submit-dialog'
import { PluginPublishSettings, usePluginSubmitCapability } from '@/features/plugin/publish-settings'
import { usePluginMarketInfo } from '@/features/plugin/use-plugin-market-info'
import { PluginSubmitBackButton } from '@/features/plugin/submit-back-button'
import { resolvePluginError } from '@/features/plugin/plugin-error-codes'
import {
  describeSubmissionError,
  getPluginVersionProgress,
  preflightGitRepository,
  submitPlugin,
  type PluginSubmissionAccepted,
  type PluginSubmissionErrorDescriptor,
  type PluginSubmitRequest,
  type PluginGitPreflightResult,
  type PluginSubmissionSourceType,
  type PluginSubmissionVisibility,
} from '@/features/plugin/plugin-submission-service'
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

/** 提交页（T09 负责路由挂载；本组件不注册路由、不动技能发布页）。 */
export function PluginSubmitPage() {
  const { t } = useTranslation()
  const queryClient = useQueryClient()
  const search = useSearch({ strict: false })
  const capability = usePluginSubmitCapability()
  const market = usePluginMarketInfo()
  const uploadEnabled = market.data?.uploadSourcesEnabled === true
  const spaces = capability.data?.namespaces ?? []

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
  const progress = useQuery({
    queryKey: ['plugin-version-progress', submission?.versionId],
    queryFn: () => getPluginVersionProgress(submission!.versionId),
    enabled: submission !== null,
    refetchInterval: (query) => {
      const status = query.state.data?.status
      return status === 'PUBLISHED' || status === 'REJECTED' || status === 'YANKED'
        ? false : submission?.pollAfterMs ?? false
    },
  })
  const [submitError, setSubmitError] = useState<PluginSubmissionErrorDescriptor | null>(null)
  const [gitPreflight, setGitPreflight] = useState<PluginGitPreflightResult | null>(null)
  const [gitPreflightRunning, setGitPreflightRunning] = useState(false)
  const displayNameEdited = useRef(false)

  const selectedNamespace = namespace || spaces.find((space) => space.available)?.namespace || ''
  const selectedSpace = spaces.find((space) => space.namespace === selectedNamespace)
  const namespaceReady = selectedNamespace.length > 0
    && (selectedSpace === undefined || selectedSpace.available)
    && capability.data?.available !== false

  const sourceValue = sourceType === 'npm'
    ? packageName.trim()
    : sourceType === 'git'
      ? repositoryUrl.trim()
      : packageFile?.name ?? ''
  const isUpload = sourceType === 'zip' || sourceType === 'folder'
  const canProceed = sourceValue.length > 0 && namespaceReady && !isPackaging && (!isUpload || uploadEnabled)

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

  if (readNamespacePrefill(search) && capability.isSuccess && !selectedSpace) {
    return (
      <main className="mx-auto w-full max-w-5xl space-y-4 px-4 py-8 sm:px-8">
        <PluginSubmitBackButton />
        <p role="alert">{t('plugin.pages.spaceUnavailable')}</p>
      </main>
    )
  }

  if (submission) {
    return (
      <main className="mx-auto w-full max-w-5xl space-y-8 px-4 py-8 sm:px-8">
        <header className="flex flex-wrap items-start justify-between gap-4">
          <div>
            <h1 className="text-2xl font-semibold">{t('plugin.submit.title')}</h1>
            <p className="text-sm text-muted-foreground">{t('plugin.submit.subtitle')}</p>
          </div>
          <PluginSubmitBackButton />
        </header>
        <section aria-labelledby="plugin-submit-received-heading" className="rounded-xl border border-border bg-card p-6">
          <h2 id="plugin-submit-received-heading" className="text-lg font-semibold">
            {t('plugin.submit.progress.title')}
          </h2>
          <p role="status" className="mt-3 text-sm font-medium">{t(`plugin.submit.progress.stage.${progress.data?.status ?? submission.status}`, { defaultValue: progress.data?.status ?? submission.status })}</p>
          <dl className="mt-4 grid gap-2 text-sm">
            <div className="flex gap-3"><dt className="text-muted-foreground">{t('plugin.submit.progress.versionId')}</dt><dd>{submission.versionId}</dd></div>
            <div className="flex gap-3"><dt className="text-muted-foreground">{t('plugin.submit.progress.status')}</dt><dd>{progress.data?.status ?? submission.status}</dd></div>
            <div className="flex gap-3"><dt className="text-muted-foreground">{t('plugin.submit.progress.pollAfter')}</dt><dd>{submission.pollAfterMs}</dd></div>
          </dl>
          <p className="mt-4 text-xs leading-5 text-muted-foreground">{t('plugin.submit.progress.receivedHint')}</p>
        </section>
      </main>
    )
  }

  return (
    <main className="mx-auto w-full max-w-5xl space-y-8 px-4 py-8 sm:px-8">
      <header className="flex flex-wrap items-start justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold">{t('plugin.submit.title')}</h1>
          <p className="text-sm text-muted-foreground">{t('plugin.submit.subtitle')}</p>
        </div>
        <PluginSubmitBackButton />
      </header>

      <div className="grid min-w-0 gap-8 lg:grid-cols-[minmax(0,1fr)_18rem]">
        <div className="min-w-0 space-y-8">
          <section aria-labelledby="plugin-source-heading" className="min-w-0 space-y-4">
            <div>
              <h2 id="plugin-source-heading" className="text-lg font-semibold">{t('plugin.submit.source.title')}</h2>
              <p className="text-sm leading-6 text-muted-foreground">{t('plugin.submit.source.help')}</p>
            </div>
            <Tabs value={sourceType} onValueChange={(value) => setSourceType(value as PluginSubmissionSourceType)}>
              <TabsList className="w-full flex-wrap gap-4">
                <TabsTrigger value="npm">{t('plugin.submit.source.tab.npm')}</TabsTrigger>
                <TabsTrigger value="git">{t('plugin.submit.source.tab.git')}</TabsTrigger>
                <TabsTrigger value="zip" disabled={!uploadEnabled}>{t('plugin.submit.source.tab.zip')}</TabsTrigger>
                <TabsTrigger value="folder" disabled={!uploadEnabled}>{t('plugin.submit.source.tab.folder')}</TabsTrigger>
              </TabsList>
              {market.data?.uploadSourcesEnabled === false && <p className="text-sm text-muted-foreground">{t('plugin.error.uploadSourceDisabled')}</p>}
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

          <section aria-labelledby="plugin-display-name-heading" className="min-w-0 space-y-2">
            <h2 id="plugin-display-name-heading" className="text-lg font-semibold">{t('plugin.submit.displayName')}</h2>
            <Input
              aria-label={t('plugin.submit.displayName')}
              value={displayName}
              maxLength={200}
              onChange={(event) => { displayNameEdited.current = true; setDisplayName(event.target.value) }}
            />
            <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.displayNameHelp')}</p>
          </section>

          <section aria-labelledby="plugin-autoparsed-heading" className="min-w-0 space-y-3">
            <h2 id="plugin-autoparsed-heading" className="text-lg font-semibold">{t('plugin.submit.autoParsed.title')}</h2>
            <dl className="rounded-xl border border-border bg-card p-5">
              {parsedRows.map((row) => (
                <div key={row.testId} data-testid={row.testId} className="grid grid-cols-[7rem_1fr] gap-3 border-b border-border/60 py-2 text-sm last:border-b-0">
                  <dt className="text-muted-foreground">{row.label}</dt>
                  <dd className="min-w-0 break-words">{row.value}</dd>
                </div>
              ))}
            </dl>
            <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.autoParsed.readonlyHint')}</p>
          </section>

          <section aria-labelledby="plugin-checklist-heading" className="min-w-0 space-y-3">
            <h2 id="plugin-checklist-heading" className="text-lg font-semibold">{t('plugin.submit.checklist.title')}</h2>
            <ul className="list-disc space-y-2 pl-5 text-sm leading-6 text-muted-foreground">
              <li>{t('plugin.submit.checklist.item.source')}</li>
              <li>{t('plugin.submit.checklist.item.version')}</li>
              <li>{t('plugin.submit.checklist.item.visibility')}</li>
              <li>{t('plugin.submit.checklist.item.labels')}</li>
            </ul>
          </section>

          {submitError && (
            <p role="alert" className="text-sm text-destructive">{t(submitError.i18nKey)}</p>
          )}
        </div>

        <PluginPublishSettings
          namespace={selectedNamespace}
          visibility={visibility}
          onNamespaceChange={setNamespace}
          onVisibilityChange={setVisibility}
          attempted={attempted}
        />
      </div>

      <footer data-testid="plugin-submit-footer" className="flex flex-wrap items-center justify-between gap-4 border-t pt-6">
        <p className="text-xs leading-5 text-muted-foreground">{t('plugin.submit.action.nextHint')}</p>
        <Button
          data-testid="plugin-submit-next"
          size="lg"
          onClick={handleNext}
          disabled={!canProceed || submitMutation.isPending}
        >
          {t('plugin.submit.action.next')}
        </Button>
      </footer>

      <ConfirmSubmitDialog
        open={confirmOpen}
        onOpenChange={setConfirmOpen}
        summary={confirmSummary}
        onConfirm={handleConfirm}
      />
    </main>
  )
}
