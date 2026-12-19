import type { DshhubIntent } from './dshhub-intents.mjs'

export interface AnalyticsConfig {
  enabled: boolean
  adapter?: string
  consent: 'denied' | 'granted'
  rules?: unknown
  adapterConfig?: Record<string, unknown>
}
export interface AnalyticsAdapter {
  send(intent: DshhubIntent): Promise<void>
  stop(): void
}
export interface AnalyticsContext { currentPageType?: () => string }
export type AdapterFactory = (config: Record<string, unknown>, prefix: string, signal?: AbortSignal, context?: AnalyticsContext) => Promise<AnalyticsAdapter>
export interface AnalyticsAPI { start(): Promise<void>; stop(): void }
export interface Diagnostic { field: string; reason: string }
