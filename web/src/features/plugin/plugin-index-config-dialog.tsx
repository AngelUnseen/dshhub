import { useCallback, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Check, Copy, FileText } from 'lucide-react'
import { usePluginIndexUrl } from './plugin-index-queries'
import { useCopyToClipboard } from '@/shared/lib/clipboard'
import { toast } from '@/shared/lib/toast'
import { Button } from '@/shared/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/shared/ui/dialog'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/shared/ui/tabs'

/**
 * 深色药丸复制按钮，与首页「Agent 自动接入」方块里的复制指令按钮同款
 * （`bg-foreground` / `text-background` + 悬停微抬起 + 复制成功换勾）。
 *
 * <p>不复用 `PluginCopyButton`：那是列表与详情页里的 outline 小按钮，
 * 放进弹窗里与左侧竖条、蓝色下划线地址不搭。
 */
function IndexPillButton({ value, labelKey, analyticsId }: { value: string; labelKey: string; analyticsId: string }) {
  const { t } = useTranslation()
  const [copied, copy] = useCopyToClipboard()

  return (
    <button
      type="button"
      data-analytics-id={analyticsId}
      onClick={() => {
        void copy(value).catch(() => {
          toast.error(t('plugin.pages.copyFailed'))
        })
      }}
      className="inline-flex w-fit shrink-0 items-center gap-2 rounded-lg bg-foreground px-4 py-2.5 text-xs font-semibold text-background shadow-sm transition-[transform,opacity,box-shadow] duration-150 hover:-translate-y-px hover:opacity-90 hover:shadow-md active:translate-y-0 active:scale-[0.98] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 motion-reduce:transform-none"
    >
      {copied ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
      {t(copied ? 'plugin.pages.copied' : labelKey)}
    </button>
  )
}

/** 手动配置面板：地址行（竖条 + 蓝色下划线地址 + 深色药丸按钮）与竖排三步说明。 */
function ManualPanel({ url }: { url: string }) {
  const { t } = useTranslation()

  return (
    <div className="space-y-4">
      <p className="text-[13px] leading-5 text-muted-foreground">{t('plugin.pages.indexManualLead')}</p>
      {/* 竖条 + 地址 + 复制按钮同一行：窄屏竖条隐藏、按钮落到地址下方 */}
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center">
        <span aria-hidden="true" className="hidden h-6 w-1 shrink-0 bg-foreground sm:block" />
        <span className="min-w-0 flex-1 break-all text-sm leading-6 text-blue-600 underline decoration-blue-300 underline-offset-4 dark:text-blue-400">{url}</span>
        <IndexPillButton value={url} labelKey="plugin.pages.copy" analyticsId="plugin.index.copy.url" />
      </div>
      {/* 三步竖排：弹窗窄，三列会把每步压成两三行碎句。 */}
      <ol className="space-y-2">
        {[1, 2, 3].map(step => (
          <li key={step} className="flex gap-2.5">
            <span
              aria-hidden="true"
              className="mt-0.5 flex h-5 w-5 shrink-0 items-center justify-center rounded-full border border-border font-mono text-[11px] text-muted-foreground"
            >
              {step}
            </span>
            <p className="text-[13px] leading-5">{t(`plugin.pages.indexStep${step}`)}</p>
          </li>
        ))}
      </ol>
    </div>
  )
}

/** Agent 配置面板：说明 + 可滚动的提示词块 + 复制提示词。 */
function AgentPanel({ prompt }: { prompt: string }) {
  const { t } = useTranslation()

  return (
    <div className="space-y-3">
      <p className="text-[13px] leading-5 text-muted-foreground">{t('plugin.pages.indexAgentHint')}</p>
      <div className="max-h-56 overflow-y-auto rounded-md border border-border bg-background px-3 py-2">
        <p className="whitespace-pre-wrap break-words text-[13px] leading-5">{prompt}</p>
      </div>
      <div className="flex justify-end">
        <IndexPillButton value={prompt} labelKey="plugin.pages.indexAgentCopy" analyticsId="plugin.index.copy.prompt" />
      </div>
    </div>
  )
}

/**
 * 两个 tab 的内容高度不同（Agent tab 的提示词块更高），切换时弹窗会跟着伸缩。
 *
 * <p>这里按「出现过的最大高度」预留：把最大值作为两个 tab 内容区的 `min-height`，
 * 于是切回较矮的手动配置时不再变矮，弹窗尺寸稳定。
 *
 * <p>**首帧即最高**：地址探测就绪后，先把 Agent 面板渲染一份不可见副本（绝对定位、
 * 不参与布局），在它的 ref 回调里量出高度并写入 `min-height`，随即卸载副本。这一更新发生在
 * 浏览器绘制前，所以弹窗打开的第一帧就是最高高度，不必等用户先切到该 tab。
 *
 * <p>不写死像素：换语言、窗口缩放导致换行变化时，`ResizeObserver` 会重新量并把更大的值记下来。
 * 代价是较矮的那个 tab 底部会留白——这是「预留」的预期表现，不是布局错误。
 */
function useReservedTabHeight(enabled: boolean) {
  const heights = useRef<Partial<Record<string, number>>>({})
  const observers = useRef(new Map<string, ResizeObserver>())
  const [reserved, setReserved] = useState(0)
  const [probed, setProbed] = useState(false)

  const record = useCallback((key: string, height: number) => {
    if (height <= (heights.current[key] ?? 0)) return
    heights.current[key] = height
    setReserved(Math.max(...Object.values(heights.current).map(value => value ?? 0)))
  }, [])

  const track = useCallback((key: string) => (node: HTMLDivElement | null) => {
    observers.current.get(key)?.disconnect()
    observers.current.delete(key)
    if (!node) return

    const apply = () => record(key, node.getBoundingClientRect().height)
    apply()
    // jsdom 没有 ResizeObserver；测试里只关心结构，不需要跟随尺寸变化。
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(apply)
    observer.observe(node)
    observers.current.set(key, observer)
  }, [record])

  // 用回调 ref 而不是 effect：副本只在弹窗真正打开时才挂载，effect 的依赖不会因为
  // 「弹窗打开」而变化，容易漏掉这一次测量。ref 回调在 DOM 插入后立刻执行，正合适。
  const probeRef = useCallback((node: HTMLDivElement | null) => {
    if (!node) return
    record('agent', node.getBoundingClientRect().height)
    setProbed(true)
  }, [record])

  return {
    reserved,
    probeRef,
    showProbe: enabled && !probed,
    trackManual: useMemo(() => track('manual'), [track]),
    trackAgent: useMemo(() => track('agent'), [track]),
  }
}

/**
 * 「为 DSH 配置插件索引」入口：按钮 + 弹窗。
 *
 * <p>索引地址原本是市场页顶部的一个区块，属于低频配置动作却占了首屏：现在收进弹窗，
 * 市场页首屏只留筛选与列表。配置内容本身不删——两个 tab 覆盖两种使用方式：
 * 手动配置（地址 + 复制 + 三步说明）与 Agent 配置（一段提示词 + 复制）。
 *
 * <p>tab 取命名空间管理页的样式（`gap-1` + 主色下边框）；地址行取首页快速接入方块的形态：
 * 左侧一道黑色竖条，地址是蓝色下划线的正文，复制按钮与地址同一行（窄屏折行）。
 *
 * <p>两个 tab 共用同一个 `usePluginIndexUrl()` 探测结果：地址拿不到时不再展示可复制的链接
 * 与依赖它的提示词（复制出去也是打不开的地址），只给错误文案与重试。探测在**打开弹窗时**
 * 才发起，页面加载不再为一段文案多打一个请求。
 */
export function PluginIndexConfigDialog() {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const indexSource = usePluginIndexUrl({ enabled: open })
  const url = indexSource.data
  const prompt = url ? t('plugin.pages.indexAgentPrompt', { url }) : ''
  const { reserved, probeRef, showProbe, trackManual, trackAgent } = useReservedTabHeight(Boolean(url))

  return (
    <>
      <Button
        variant="outline"
        data-analytics-id="plugin.index.config"
        onClick={() => setOpen(true)}
      >
        <FileText aria-hidden="true" className="h-4 w-4" />
        {t('plugin.pages.indexConfig')}
      </Button>

      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t('plugin.pages.indexConfig')}</DialogTitle>
            <DialogDescription>{t('plugin.pages.indexConfigDescription')}</DialogDescription>
          </DialogHeader>

          {indexSource.isPending ? (
            <p role="status" className="text-sm text-muted-foreground">{t('common.loading')}</p>
          ) : indexSource.isError || !url ? (
            <div role="alert" className="flex flex-wrap items-center gap-3">
              <span className="text-sm">{t('plugin.pages.indexUnavailable')}</span>
              <Button variant="outline" size="sm" onClick={() => void indexSource.refetch()}>
                {t('plugin.labels.retry')}
              </Button>
            </div>
          ) : (
            <Tabs defaultValue="manual" className="space-y-4">
              <TabsList className="w-full gap-1">
                <TabsTrigger className="px-4" value="manual" data-analytics-id="plugin.index.manual">
                  {t('plugin.pages.indexTabManual')}
                </TabsTrigger>
                <TabsTrigger className="px-4" value="agent" data-analytics-id="plugin.index.agent">
                  {t('plugin.pages.indexTabAgent')}
                </TabsTrigger>
              </TabsList>

              {/*
                首帧预量用的不可见副本：宽度与真实面板一致（inset-x-6 对齐弹窗内容宽），
                量完立刻卸载，不参与布局、不可点击、不进可访问树。
              */}
              {showProbe ? (
                <div ref={probeRef} inert aria-hidden="true" className="pointer-events-none invisible absolute inset-x-6 top-0">
                  <AgentPanel prompt={prompt} />
                </div>
              ) : null}

              {/* 两个 tab 共用预留高度：切到较矮的手动配置时底部留白，弹窗尺寸不跳 */}
              <TabsContent ref={trackManual} style={{ minHeight: reserved || undefined }} value="manual">
                <ManualPanel url={url} />
              </TabsContent>

              <TabsContent ref={trackAgent} style={{ minHeight: reserved || undefined }} value="agent">
                <AgentPanel prompt={prompt} />
              </TabsContent>
            </Tabs>
          )}
        </DialogContent>
      </Dialog>
    </>
  )
}
