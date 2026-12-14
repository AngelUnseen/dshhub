import { useRef, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { ChevronDown, Download, Sparkles } from 'lucide-react'
import { clientDownloadFileUrl } from '@/api/client-downloads'
import { APP_FRAME_CLASS_NAME } from '@/shared/lib/layout-frame'
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from '@/shared/ui/dropdown-menu'
import { platformShortLabel } from './client-download'
import { useClientDownloadCatalogue } from './use-client-downloads'

/** Menu width in px, taken from the reference page so both menus read the same. */
const PLATFORM_MENU_WIDTH = 216

const SECTION_CLASS_NAME = 'relative w-full border-y border-border/70 bg-background py-16 md:py-24'

/**
 * Landing band for the DSH desktop client.
 *
 * Mirrors the product page composition (preview badge, product title, promise, description,
 * split download button) while keeping the site's own theme tokens. The chevron only switches
 * platform: each entry is the platform label with its system requirement underneath, and both
 * come from the backstage-configured catalogue. Only the latest published package of each
 * platform is ever exposed here.
 *
 * The band has three explicit states and every one of them keeps the section anchor in place:
 * loading renders a skeleton (never a button that cannot be clicked), nothing to offer renders a
 * muted button, and only the ready state renders the split download button.
 */
export function ClientDownloadSection() {
  const { t } = useTranslation()
  const { data, isPending } = useClientDownloadCatalogue()
  const [platformId, setPlatformId] = useState('')
  const [menuOffset, setMenuOffset] = useState(0)
  const groupRef = useRef<HTMLDivElement>(null)
  const triggerRef = useRef<HTMLButtonElement>(null)
  const downloads = data?.downloads ?? []
  const active = downloads.find((entry) => entry.platform.id === platformId) ?? downloads[0]

  if (isPending) return <ClientDownloadSkeleton />

  // No package to offer — an empty catalogue and a failed request look the same to a visitor, so
  // both keep the product copy and show the muted button. A catalogue cached by an earlier success
  // still wins over this branch: a failed refetch must not take a working button away.
  if (downloads.length === 0 || !active) return <ClientDownloadNotReady />

  /**
   * The Radix trigger is only the chevron, while the reference page anchors the menu to the left
   * edge of the whole split button. Shift the content left by the chevron's offset inside the group.
   */
  const alignMenuToGroup = () => {
    const group = groupRef.current
    const trigger = triggerRef.current
    if (!group || !trigger) return
    setMenuOffset(group.getBoundingClientRect().left - trigger.getBoundingClientRect().left)
  }

  return (
    <ClientDownloadShell>
      <div className="mx-auto mt-6 max-w-2xl space-y-1 text-[15px] leading-7 text-muted-foreground md:mt-7 md:text-base md:leading-8">
        <p>{t('landing.download.description')}</p>
        <p>{t('landing.download.descriptionSecondary')}</p>
      </div>

      <div className="mt-10 flex justify-center">
        <div
          ref={groupRef}
          className="inline-flex items-stretch overflow-hidden rounded-full bg-primary text-primary-foreground shadow-[var(--shadow-card)]"
        >
          <a
            data-analytics-id="download.client.start"
            href={clientDownloadFileUrl(active.release.downloadUrl)}
            download={active.release.fileName}
            className="inline-flex items-center gap-2.5 py-[1.05rem] pl-7 pr-6 text-sm font-semibold transition-colors duration-150 hover:bg-primary/90 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background"
          >
            <Download className="h-[18px] w-[18px]" strokeWidth={2} />
            {t('landing.download.action', { platform: platformShortLabel(active.platform) })}
          </a>
          <span className="my-3 w-px shrink-0 bg-primary-foreground/20" aria-hidden />
          <DropdownMenu onOpenChange={(open) => open && alignMenuToGroup()}>
            <DropdownMenuTrigger asChild>
              <button
                ref={triggerRef}
                type="button"
                aria-label={t('landing.download.optionsLabel')}
                className="inline-flex items-center px-5 transition-colors duration-150 hover:bg-primary/90 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring focus-visible:ring-offset-2 focus-visible:ring-offset-background"
              >
                <ChevronDown className="h-4 w-4" strokeWidth={2} />
              </button>
            </DropdownMenuTrigger>
            {/* Anchored to the split button's left edge like the reference; in-tree content
                inherits the section's text-center, so alignment is reset explicitly. */}
            <DropdownMenuContent
              align="start"
              alignOffset={menuOffset}
              sideOffset={8}
              style={{ width: PLATFORM_MENU_WIDTH }}
              className="rounded-2xl p-2 text-left"
            >
              {downloads.map(({ platform }) => (
                <DropdownMenuItem
                  key={platform.id}
                  data-analytics-id="download.client.platform"
                  onSelect={() => setPlatformId(platform.id)}
                  className="flex-col items-start gap-0.5 rounded-xl px-3.5 py-2.5"
                >
                  <span className="max-w-full truncate text-[15px] font-medium text-foreground">{platform.label}</span>
                  <span className="line-clamp-2 max-w-full text-[13px] leading-5 text-muted-foreground">
                    {platform.requirement}
                  </span>
                </DropdownMenuItem>
              ))}
            </DropdownMenuContent>
          </DropdownMenu>
        </div>
      </div>
    </ClientDownloadShell>
  )
}

/** Shared anchor: badge, product title and subtitle never depend on the catalogue. */
function ClientDownloadShell({ children }: { children: ReactNode }) {
  const { t } = useTranslation()

  return (
    <section aria-labelledby="client-download-title" className={SECTION_CLASS_NAME}>
      <div className={APP_FRAME_CLASS_NAME}>
        <div className="mx-auto max-w-3xl text-center">
          <span className="inline-flex items-center gap-2 text-xs font-medium text-muted-foreground">
            <Sparkles className="h-3.5 w-3.5 text-muted-foreground" strokeWidth={1.75} />
            {t('landing.download.badge')}
          </span>

          <h2 id="client-download-title" className="mt-7 text-foreground">
            <span className="block text-[2.1rem] font-medium leading-[1.12] tracking-tight sm:text-[2.5rem] md:text-[3.4rem]">
              {t('landing.download.title')}
            </span>
            <span className="mt-2.5 block whitespace-pre-wrap text-[1.9rem] font-medium leading-[1.16] tracking-tight sm:text-[2.35rem] md:mt-3 md:text-[3.2rem]">
              {t('landing.download.subtitle')}
            </span>
          </h2>

          {children}
        </div>
      </div>
    </section>
  )
}

/**
 * Placeholder for the first load. It mirrors the ready layout instead of showing a disabled
 * button, so a visitor never sees a control that looks broken for the duration of the request.
 */
function ClientDownloadSkeleton() {
  const { t } = useTranslation()

  return (
    <ClientDownloadShell>
      <div className="mx-auto mt-6 max-w-2xl space-y-2 md:mt-7" aria-hidden>
        <div className="mx-auto h-4 w-full animate-shimmer rounded-md" />
        <div className="mx-auto h-4 w-2/3 animate-shimmer rounded-md" />
      </div>
      <div className="mt-10 flex justify-center" aria-hidden>
        <div className="h-[3.35rem] w-56 animate-shimmer rounded-full" />
      </div>
      <p role="status" className="sr-only">{t('common.loading')}</p>
    </ClientDownloadShell>
  )
}

/**
 * Nothing to download: the catalogue is empty or the request failed. An anonymous visitor has no
 * use for the distinction, so the product copy stays intact and the split button gives way to a
 * single muted button whose own label says the package is not available yet.
 */
function ClientDownloadNotReady() {
  const { t } = useTranslation()

  return (
    <ClientDownloadShell>
      <div className="mx-auto mt-6 max-w-2xl space-y-1 text-[15px] leading-7 text-muted-foreground md:mt-7 md:text-base md:leading-8">
        <p>{t('landing.download.description')}</p>
        <p>{t('landing.download.descriptionSecondary')}</p>
      </div>

      <div className="mt-10 flex justify-center">
        <button
          type="button"
          disabled
          className="inline-flex cursor-not-allowed items-center gap-2.5 rounded-full bg-secondary py-[1.05rem] pl-7 pr-6 text-sm font-semibold text-muted-foreground"
        >
          <Download className="h-[18px] w-[18px]" strokeWidth={2} />
          {t('landing.download.comingSoon')}
        </button>
      </div>
    </ClientDownloadShell>
  )
}
