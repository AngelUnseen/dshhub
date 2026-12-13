/** @vitest-environment jsdom */

import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { PluginDetailPage } from './plugin-detail'

const gitUrl = 'ssh://git@git.corp.example/team/dsh-plugin.git'
const commit = '0123456789abcdef0123456789abcdef01234567'

let gitFields: { gitUrl?: string | null; gitCommit?: string | null }

vi.mock('@tanstack/react-router', () => ({
  useParams: () => ({ namespace: 'team', slug: 'demo' }),
  // 详情页与技能侧同形后带返回按钮：来源由 returnTo 决定，这里给空 search 走默认回市场分支。
  useSearch: () => ({}),
  useNavigate: () => vi.fn(),
}))
vi.mock('@tanstack/react-query', async importOriginal => ({
  ...await importOriginal<typeof import('@tanstack/react-query')>(),
  useMutation: () => ({ isPending: false, mutate: vi.fn() }),
  // 重试发布成功后页面会失效插件缓存；本文件不挂 Provider，这里给一个可调用的桩。
  useQueryClient: () => ({ invalidateQueries: vi.fn() }),
  useQuery: () => ({ isPending: false, isFetching: false, isError: false, data: undefined, error: null }),
}))
vi.mock('react-i18next', async importOriginal => ({
  ...await importOriginal<typeof import('react-i18next')>(),
  useTranslation: () => ({
    t: (key: string, options?: { count?: number; version?: string; coordinate?: string; command?: string }) =>
      [key, options?.count ?? options?.version ?? options?.coordinate, options?.command]
        .filter(value => value !== undefined).join(' '),
    i18n: { resolvedLanguage: 'zh' },
  }),
}))
vi.mock('@/features/auth/use-auth', () => ({ useAuth: () => ({ user: null, hasRole: () => false }) }))
// 概述正文与技能侧同一分工：正文单独取（/versions/{v}/file?path=README.md），这里不需要正文。
vi.mock('@/features/plugin/plugin-readme-queries', () => ({
  usePluginReadme: () => ({ isPending: false, isError: false, data: '' }),
}))
// 删除入口在无管理身份时不会渲染，但仍要避开 API 客户端（含 i18n 初始化）的传递依赖。
vi.mock('@/features/plugin/plugin-delete', () => ({
  DELETABLE_VERSION_STATUSES: [],
  canDeletePluginVersion: () => false,
  deletePlugin: vi.fn(),
  deletePluginVersion: vi.fn(),
}))
vi.mock('@/features/plugin/plugin-label-chips', () => ({ PluginHeaderLabels: () => null }))
vi.mock('@/features/plugin/plugin-label-panel', () => ({ PluginLabelPanel: () => null }))
vi.mock('@/features/plugin/plugin-visibility-dialog', () => ({ PluginVisibilityDialog: () => null }))
vi.mock('@/features/security-audit/security-audit-summary', () => ({ SecurityAuditSummary: () => null }))
vi.mock('@/features/plugin/plugin-governance-control', () => ({
  PluginLifecycleControl: () => null,
  PluginGovernanceControl: () => null,
  PluginVersionYankButton: () => null,
}))
vi.mock('@/features/plugin/plugin-label-queries', () => ({
  toPluginLabels: () => [],
  usePluginLabelDetail: () => ({
    dataUpdatedAt: Date.now(),
    refetch: vi.fn(),
    data: {
      packageName: 'demo',
      visibility: 'PUBLIC',
      // 安装提示词由前端组装：这里只需要包名与已上架版本两项事实。
      publishedVersion: { id: 1, version: '2.0.0', status: 'PUBLISHED' },
      resolutionMode: 'PUBLISHED',
      ...gitFields,
    },
  }),
}))
vi.mock('@/features/plugin/plugin-version-queries', () => ({
  usePluginVersions: () => ({
    data: [{ version: '2.0.0', latest: true, sourceType: 'git' }],
    refetch: vi.fn(),
  }),
}))

afterEach(() => {
  cleanup()
})

it('T14 验收 9：Git 来源详情展示最新上架版本锁定的 commit 与仓库地址', () => {
  gitFields = { gitUrl, gitCommit: commit }

  render(<PluginDetailPage />)

  expect(screen.getByTestId('plugin-git-source')).toBeTruthy()
  expect(screen.getByText(new RegExp(commit))).toBeTruthy()
  expect(screen.getByText(new RegExp(gitUrl.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')))).toBeTruthy()
  expect(screen.getByText('plugin.detail.source.resolvedHint')).toBeTruthy()
})

it('T14 验收 9：非 Git 来源详情不展示 Git 溯源区', () => {
  gitFields = {}

  render(<PluginDetailPage />)

  expect(screen.queryByTestId('plugin-git-source')).toBeNull()
})
