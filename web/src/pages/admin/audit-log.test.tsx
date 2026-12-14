import type { ReactNode } from 'react'
import { describe, expect, it, vi } from 'vitest'

// AuditLogPage is a JSX-heavy component with local state and hooks.
// These tests render it statically and assert the filter/table contracts that
// the page owns: which actions are offered, and how rows are rendered.

vi.mock('react-i18next', async () => {
  const actual = await vi.importActual<typeof import('react-i18next')>('react-i18next')
  return {
    ...actual,
    useTranslation: () => ({
      t: (key: string) => key,
      i18n: { language: 'en' },
    }),
  }
})

vi.mock('@/shared/lib/date-time', () => ({
  formatLocalDateTime: (value: string) => value,
}))

vi.mock('@/shared/ui/card', () => ({
  Card: ({ children }: { children: ReactNode }) => children,
}))

vi.mock('@/shared/ui/input', () => ({
  Input: () => null,
}))

vi.mock('@/shared/ui/button', () => ({
  Button: ({ children }: { children: ReactNode }) => children,
}))

vi.mock('@/shared/ui/searchable-select', () => ({
  SearchableSelect: ({ groups }: {
    groups: readonly { label?: string; options: readonly { value: string; label: string }[] }[]
  }) => (
    <div>
      {groups.map((group, index) => (
        <div key={group.label ?? index}>
          {group.label ? <span>{group.label}</span> : null}
          {group.options.map((option) => <span key={option.value || '__all__'}>{option.label}</span>)}
        </div>
      ))}
    </div>
  ),
}))

vi.mock('@/shared/ui/tooltip', () => ({
  Tooltip: ({ content, children }: { content: string; children: ReactNode }) => (
    <span data-tooltip-content={content}>{children}</span>
  ),
}))

vi.mock('@/shared/ui/table', () => ({
  Table: ({ children }: { children: ReactNode }) => children,
  TableBody: ({ children }: { children: ReactNode }) => children,
  TableCell: ({ children }: { children: ReactNode }) => children,
  TableHead: ({ children }: { children: ReactNode }) => children,
  TableHeader: ({ children }: { children: ReactNode }) => children,
  TableRow: ({ children }: { children: ReactNode }) => children,
}))

const useAuditLogMock = vi.fn()
vi.mock('@/features/admin/use-audit-log', () => ({
  useAuditLog: () => useAuditLogMock(),
}))

import { renderToStaticMarkup } from 'react-dom/server'
import { AuditLogPage } from './audit-log'

const emptyResult = { data: { items: [], total: 0, page: 0, size: 20 }, isLoading: false }

describe('AuditLogPage', () => {
  it('exports a named component function', () => {
    expect(typeof AuditLogPage).toBe('function')
  })

  it('renders the empty state when there are no audit logs', () => {
    useAuditLogMock.mockReturnValue(emptyResult)

    const html = renderToStaticMarkup(<AuditLogPage />)
    expect(html).toContain('auditLog.empty')
  })

  it('renders the page title and subtitle', () => {
    useAuditLogMock.mockReturnValue({
      data: null,
      isLoading: true,
    })

    const html = renderToStaticMarkup(<AuditLogPage />)
    expect(html).toContain('auditLog.title')
    expect(html).toContain('auditLog.subtitle')
  })

  it('offers skill and plugin governance actions side by side in the filter', () => {
    useAuditLogMock.mockReturnValue(emptyResult)

    const html = renderToStaticMarkup(<AuditLogPage />)

    for (const labelKey of [
      'auditAction.hideSkill',
      'auditAction.yankSkillVersion',
      'auditAction.hidePlugin',
      'auditAction.unhidePlugin',
      'auditAction.archivePlugin',
      'auditAction.unarchivePlugin',
      'auditAction.yankPluginVersion',
    ]) {
      expect(html).toContain(labelKey)
    }
  })

  it('exposes plugin version and governance actions introduced by the AuditAction enum', () => {
    useAuditLogMock.mockReturnValue(emptyResult)

    const html = renderToStaticMarkup(<AuditLogPage />)

    for (const labelKey of [
      'auditAction.pluginSubmitReview',
      'auditAction.pluginConfirmPublish',
      'auditAction.pluginReviewWithdraw',
      'auditAction.pluginVersionListed',
      'auditAction.pluginVersionPublishFailed',
      'auditAction.pluginVisibilityChanged',
    ]) {
      expect(html).toContain(labelKey)
    }
    expect(html).toContain('auditLog.filterGroup.pluginGovernance')
  })

  it('no longer offers the stale CLI_PUBLISH filter', () => {
    useAuditLogMock.mockReturnValue(emptyResult)

    const html = renderToStaticMarkup(<AuditLogPage />)
    expect(html).not.toContain('auditAction.cliPublish')
  })

  it('renders the action column with the localized label instead of the raw code', () => {
    useAuditLogMock.mockReturnValue({
      data: {
        items: [{
          id: 1,
          action: 'PLUGIN_CONFIRM_PUBLISH',
          userId: 'admin',
          username: 'Admin',
          ipAddress: '127.0.0.1',
          details: '{"version":"1.0.0"}',
          resourceType: 'PLUGIN_VERSION',
          resourceId: '9',
          timestamp: '2026-03-18T02:03:04Z',
        }],
        total: 1,
        page: 0,
        size: 20,
      },
      isLoading: false,
    })

    const html = renderToStaticMarkup(<AuditLogPage />)
    expect(html).toContain('auditAction.pluginConfirmPublish')
    expect(html).not.toContain('>PLUGIN_CONFIRM_PUBLISH<')
  })

  it('wraps the detail cell so the full value is available on hover', () => {
    useAuditLogMock.mockReturnValue({
      data: {
        items: [{
          id: 2,
          action: 'HIDE_SKILL',
          userId: 'admin',
          username: 'Admin',
          ipAddress: '127.0.0.1',
          details: '{"reason":"policy"}',
          resourceType: 'SKILL',
          resourceId: '10',
          timestamp: '2026-03-18T02:03:04Z',
        }],
        total: 1,
        page: 0,
        size: 20,
      },
      isLoading: false,
    })

    const html = renderToStaticMarkup(<AuditLogPage />)
    expect(html).toContain('data-tooltip-content="{&quot;reason&quot;:&quot;policy&quot;}"')
  })
})
