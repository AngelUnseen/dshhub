/**
 * Presentation helpers for the client download band.
 *
 * <p>All catalogue state lives behind the API now (`@/api/client-downloads`); this module only
 * keeps the pure formatting rules that both the landing band and the backstage share, so the two
 * screens cannot drift on how a platform is named or how a package size is written.
 */
import type { ClientPlatform } from '@/api/client-downloads'

export type {
  AdminClientDownloadOverview,
  ClientDownloadCatalogue,
  ClientDownloadRelease,
  ClientPlatform,
  ClientPlatformDownload,
  ClientPlatformInput,
  ClientReleaseInput,
  PlatformMoveDirection,
  ReleaseMutationResult,
} from '@/api/client-downloads'

/** Mirrors the server-side hard limit so the form can reject an oversized file before uploading. */
export const MAX_PACKAGE_BYTES = 500 * 1024 * 1024

export function formatPackageSize(bytes: number): string {
  if (bytes >= 1e9) return `${(bytes / 1e9).toFixed(1)} GB`
  return `${(bytes / 1e6).toFixed(1)} MB`
}

/**
 * Base name for the download button. The platform label keeps the architecture for the menu
 * (`Windows 7（64 位）`), while the button reads like the reference page (`下载 Windows 7 版`).
 */
export function platformShortLabel(platform: ClientPlatform): string {
  return platform.label.replace(/[（(][^）)]*[）)]/g, '').trim() || platform.label
}
