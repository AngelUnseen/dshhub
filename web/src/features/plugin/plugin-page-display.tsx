import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { components } from '@/api/generated/schema'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'

export type PluginLifecycle = 'PENDING' | 'PUBLISHED' | 'HIDDEN' | 'ARCHIVED'

/**
 * 插件生命周期版本快照；与技能侧 `SkillLifecycleVersionResponse` 同一组字段。
 *
 * `buildAttempt` / `buildError` 是服务端构建的两项诊断（owner 视角才有）。生成契约尚未同步
 * 这两个字段，这里做**增量扩展**：不改 `api/generated/schema.d.ts`（生成文件禁手改），
 * 只在消费端声明可选字段。
 */
export type PluginLifecycleVersion = components['schemas']['PluginLifecycleVersionResponse'] & {
  buildAttempt?: number | null
  buildError?: string | null
}

/** 详情 / 卡片上版本展示所需的三个投影字段；字段名与技能侧一一对应。 */
export type PluginLifecycleCarrier = {
  headlineVersion?: PluginLifecycleVersion | null
  publishedVersion?: PluginLifecycleVersion | null
  ownerPreviewVersion?: PluginLifecycleVersion | null
  resolutionMode?: string
}

/** 页面应当展示的版本：已上架优先，无上架版本时是作者预览那份（由后端投影决定）。 */
export function getPluginHeadlineVersion(plugin: PluginLifecycleCarrier): PluginLifecycleVersion | null {
  return plugin.headlineVersion ?? null
}

export function getPluginPublishedVersion(plugin: PluginLifecycleCarrier): PluginLifecycleVersion | null {
  return plugin.publishedVersion ?? null
}

export function getPluginOwnerPreviewVersion(plugin: PluginLifecycleCarrier): PluginLifecycleVersion | null {
  return plugin.ownerPreviewVersion ?? null
}

/** 是否存在「比已上架版本更新的待审版本」；与技能侧 `hasPendingOwnerPreview` 同义。 */
export function hasPluginPendingPreview(plugin: PluginLifecycleCarrier): boolean {
  return plugin.ownerPreviewVersion?.status === 'PENDING_REVIEW'
}

/**
 * 列表徽标文案 ← 版本状态。
 *
 * <p>与技能侧同一张判定表（`my-plugins` 与 `my-skills` 的徽标因此逐档对齐），
 * 只补插件独有的三档：{@code PUBLISHING} / {@code PUBLISH_FAILED}（上传型来源代发）
 * 与 {@code YANKED}。技能侧同步发布，不存在这三档。
 *
 * @param status 头条版本状态；{@code null} 表示这份插件还没有任何版本
 * @param hasPublished 是否已有已上架版本——决定待审文案说「审核中」还是「更新待审核」
 */
export function pluginStatusLabelKey(status: string | null | undefined, hasPublished: boolean): string {
  switch (status) {
    case 'DRAFT':
      return 'plugin.pages.draftStatus'
    case 'SCANNING':
      return 'mySkills.statusScanning'
    case 'SCAN_FAILED':
      return 'mySkills.statusScanFailed'
    case 'UPLOADED':
      return 'skillDetail.versionStatusUploaded'
    case 'PENDING_REVIEW':
      return hasPublished ? 'mySkills.statusUpdatePendingReview' : 'plugin.visibility.namespaceList.status.PENDING'
    case 'BUILDING':
      return 'plugin.draft.stage.BUILDING'
    case 'BUILD_FAILED':
      return 'plugin.draft.stage.BUILD_FAILED'
    case 'PUBLISHING':
      return 'plugin.review.publishState.PUBLISHING'
    case 'PUBLISH_FAILED':
      return 'plugin.review.publishState.FAILED'
    case 'PUBLISHED':
      return 'plugin.visibility.namespaceList.status.PUBLISHED'
    case 'REJECTED':
      return 'mySkills.statusRejected'
    case 'YANKED':
      return 'plugin.owned.statusYanked'
    case 'HIDDEN':
      return 'plugin.visibility.namespaceList.status.HIDDEN'
    case 'ARCHIVED':
      return 'plugin.visibility.namespaceList.status.ARCHIVED'
    default:
      // 没有任何版本：与技能侧「无可展示版本」同档，显示未上架而不是猜一个审核态。
      return 'plugin.pages.draftStatus'
  }
}

/**
 * 详情页当前展示的是「只有作者能看的草稿」——与技能侧
 * `isOwnerPreviewResolution` 同一判定：口径是 OWNER_PREVIEW 且 headline 不是已上架版本。
 *
 * <p>单独判 `resolutionMode` 是不够的：已上架插件在作者视角下也可能带回预览模板，
 * 那一份不属于草稿页面。
 */
export function isPluginOwnerPreview(plugin: PluginLifecycleCarrier): boolean {
  return plugin.resolutionMode === 'OWNER_PREVIEW' && plugin.headlineVersion?.status !== 'PUBLISHED'
}

/**
 * 展示态由后端两个正交字段派生，和后端 `Plugin#isPublished()` 同一口径：
 * 归档优先；其次隐藏；最后「有没有已发布版本」。
 *
 * 四档是**派生展示态**，不是 `PluginStatus` 的取值——`PluginStatus` 只有 ACTIVE / ARCHIVED。
 * 命名与技能侧 `SkillVersionStatus.PUBLISHED` 对齐，不用 LISTED。
 */
export function pluginLifecycle(plugin: {
  status?: string
  hidden?: boolean
  publishedVersion?: PluginLifecycleVersion | null
}): PluginLifecycle {
  if (plugin.status === 'ARCHIVED') return 'ARCHIVED'
  if (plugin.hidden) return 'HIDDEN'
  return plugin.publishedVersion ? 'PUBLISHED' : 'PENDING'
}

/**
 * 没有已上架版本时的在途阶段。
 *
 * <p>列表里此前把这类插件一律标成「待审核」，但「我的插件」拿不到版本审核状态：摘要响应只下发
 * `awaitingPublishVersion`（上传型来源的 PUBLISHING / PUBLISH_FAILED）与 `publishError`。
 * 硬把三者都说成「待审核」会让作者以为在等审核、实际在等发布或已经发布失败。
 * 因此只按能证实的事实分档，「还在审 / 刚上传」一律落到 `DRAFT`（未上架），
 * 不猜一个更细的状态。
 */
export type PluginDraftPhase = 'DRAFT' | 'PUBLISHING' | 'PUBLISH_FAILED'

export function pluginDraftPhase(plugin: {
  awaitingPublishVersion?: string | null
  publishError?: string | null
}): PluginDraftPhase {
  if (plugin.publishError) return 'PUBLISH_FAILED'
  if (plugin.awaitingPublishVersion) return 'PUBLISHING'
  return 'DRAFT'
}

/**
 * 插件头像地址 → 交给 `SkillAvatar` 的入参。
 *
 * <p>插件详情的 `avatarUrl` 是服务端下发的绝对地址，而 `SkillAvatar` 会按部署 base path 再补一次
 * 前缀；直接把绝对地址传进去会在子路径部署下被拼成 `/dshhub/https://...`。同源地址因此收敛成
 * 路径再交出去（前缀由组件统一补），非同源地址（例如独立对象存储）原样返回。
 */
export function pluginAvatarPath(url?: string | null): string | null {
  if (!url) return null
  try {
    const parsed = new URL(url, window.location.origin)
    return parsed.origin === window.location.origin ? `${parsed.pathname}${parsed.search}` : url
  } catch {
    return url
  }
}

/**
 * 头像占位的首字符：与技能侧同样取名称首字母，但跳过前导的 `@` / 连字符等非文字字符
 * （包名形态的名称会以 `@` 开头，直接取首字符会渲染成一个孤零零的 `@`）。
 */
export function pluginAvatarInitial(name: string): string {
  const trimmed = name.trim()
  return trimmed.replace(/^[^\p{L}\p{N}]+/u, '') || trimmed
}

/**
 * 复制按钮。`prompt` 只是「复制安装提示词」这一种固定文案的简写；
 * 复制成功态统一为 `plugin.pages.copied`。
 */
export function PluginCopyButton({ value, prompt = false, onCopied }: { value: string | (() => string | Promise<string>); prompt?: boolean; onCopied?: () => void }) {
  const { t } = useTranslation()
  const [copied, copy] = useCopyToClipboard()
  const [copying, setCopying] = useState(false)

  async function handleCopy() {
    setCopying(true)
    try {
      const text = typeof value === 'function' ? value() : value
      await copy(typeof text === 'string' ? text : await text)
      onCopied?.()
    } catch {
      toast.error(t('plugin.pages.copyFailed'))
    } finally {
      setCopying(false)
    }
  }

  return (
    <Button variant="outline" size="sm" disabled={copying} onClick={() => void handleCopy()}>
      <span aria-live="polite">{t(copied ? 'plugin.pages.copied' : prompt ? 'plugin.pages.copyPrompt' : 'plugin.pages.copy')}</span>
    </Button>
  )
}
