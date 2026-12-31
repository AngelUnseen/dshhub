import { lazy, Suspense, type ComponentType } from 'react'
import { useTranslation } from 'react-i18next'
import { createRouter, createRoute, createRootRoute, redirect } from '@tanstack/react-router'
import { Layout } from './layout'
import { getCurrentUser } from '@/api/client'
import { RoleGuard } from '@/shared/components/role-guard'
import { RouteError } from '@/shared/components/route-error'
import { createRedirectAuthenticated, createRequireAuth, isSafeAuthReturnTo } from '@/shared/lib/auth-route'
import { clearDynamicImportReloadGuard, recoverFromDynamicImportError } from '@/shared/lib/dynamic-import-recovery'
import { normalizeSearchQuery } from '@/shared/lib/search-query'
import { validateDashboardListSearch } from '@/shared/lib/dashboard-list-search'
import { captureInvitationFragment } from '@/shared/lib/namespace-invitation'
import { validateReviewSearch } from '@/features/review/review-route-search'
import {
  isPluginMarketSort,
  type PluginMarketSearch,
} from '@/features/plugin/plugin-market-search'

/**
 * Central route registry for the DSHHub web app.
 *
 * This file keeps route declarations, auth redirects, role-based wrappers, and search-param
 * normalization in one place so route behavior remains explicit.
 */
// Capture original URL before TanStack Router rewrites it
const ORIGINAL_URL_SEARCH = typeof window !== 'undefined' ? window.location.search : ''
captureInvitationFragment()

// Export for use in cli-auth page
export { ORIGINAL_URL_SEARCH }

function RouteLoadingFallback() {
  const { t } = useTranslation()
  return (
    <div className="flex min-h-[40vh] items-center justify-center text-sm text-muted-foreground">
      {t('common.loading')}
    </div>
  )
}

function SilentRouteFallback() {
  return <div className="min-h-[40vh]" aria-hidden />
}

interface LazyRouteOptions {
  silentFallback?: boolean
}

function createLazyRouteComponent<TModule extends Record<string, unknown>>(
  importer: () => Promise<TModule>,
  exportName: keyof TModule,
  options: LazyRouteOptions = {},
) {
  // Most pages keep the visible route fallback. Dashboard-like tab pages can opt into a silent
  // route fallback so their own local data skeleton remains the only loading state users see.
  const LazyComponent = lazy(async () => {
    const module = await importer().catch((error) => {
      if (recoverFromDynamicImportError(error)) {
        return new Promise<never>(() => {})
      }
      throw error
    })
    // Router resolution can finish before React.lazy imports the route module. Only clear the
    // one-time reload guard after the chunk itself has loaded successfully.
    clearDynamicImportReloadGuard()
    return { default: module[exportName] as ComponentType<Record<string, unknown>> }
  })

  return function LazyRouteComponent(props: Record<string, unknown>) {
    return (
      <Suspense fallback={options.silentFallback ? <SilentRouteFallback /> : <RouteLoadingFallback />}>
        <LazyComponent {...props} />
      </Suspense>
    )
  }
}

function createRoleProtectedRouteComponent<TModule extends Record<string, unknown>>(
  importer: () => Promise<TModule>,
  exportName: keyof TModule,
  allowedRoles: readonly string[],
  options: LazyRouteOptions = {},
) {
  // Role checks stay at the route edge so page modules can assume the minimum permission level.
  const RouteComponent = createLazyRouteComponent(importer, exportName, options)

  return function RoleProtectedRouteComponent(props: Record<string, unknown>) {
    return (
      <RoleGuard allowedRoles={allowedRoles}>
        <RouteComponent {...props} />
      </RoleGuard>
    )
  }
}

const FeaturedPage = createLazyRouteComponent(() => import('@/pages/recommendations'), 'FeaturedPage')
const RecommendationTopicPage = createLazyRouteComponent(() => import('@/pages/recommendations'), 'RecommendationTopicPage')
const LandingPage = createLazyRouteComponent(() => import('@/pages/landing'), 'LandingPage')
const LoginPage = createLazyRouteComponent(() => import('@/pages/login'), 'LoginPage')
const DeviceAuthPage = createLazyRouteComponent(() => import('@/pages/device'), 'DeviceAuthPage')
const RegisterPage = createLazyRouteComponent(() => import('@/pages/register'), 'RegisterPage')
const ResetPasswordPage = createLazyRouteComponent(() => import('@/pages/reset-password'), 'ResetPasswordPage')
const PrivacyPolicyPage = createLazyRouteComponent(() => import('@/pages/privacy'), 'PrivacyPolicyPage')
const SkillsMarketPage = createLazyRouteComponent(() => import('@/pages/skills-market'), 'SkillsMarketPage')
const PluginsPage = createLazyRouteComponent(() => import('@/pages/plugins'), 'PluginsPage')
const MyPluginsPage = createLazyRouteComponent(() => import('@/pages/dashboard/my-plugins'), 'MyPluginsPage')
const PluginPublishPage = createLazyRouteComponent(() => import('@/pages/plugins/publish'), 'PluginPublishPage')
const NamespacePluginsPage = createLazyRouteComponent(() => import('@/pages/dashboard/namespace-plugins'), 'NamespacePluginsPage')
const PluginDetailPage = createLazyRouteComponent(() => import('@/pages/plugin-detail'), 'PluginDetailPage')
const SuiteDetailPage = createLazyRouteComponent(() => import('@/pages/suite-detail'), 'SuiteDetailPage')
const TermsOfServicePage = createLazyRouteComponent(() => import('@/pages/terms'), 'TermsOfServicePage')
const NamespacePage = createLazyRouteComponent(() => import('@/pages/namespace'), 'NamespacePage')
const JoinPage = createLazyRouteComponent(() => import('@/pages/join'), 'JoinPage')
const SkillDetailPage = createLazyRouteComponent(() => import('@/pages/skill-detail'), 'SkillDetailPage')
const SkillVersionComparePage = createLazyRouteComponent(() => import('@/pages/skill-version-compare'), 'SkillVersionComparePage')
const dashboardRouteOptions = { silentFallback: true } satisfies LazyRouteOptions

const DashboardPage = createLazyRouteComponent(() => import('@/pages/dashboard'), 'DashboardPage', dashboardRouteOptions)
const MySkillsPage = createLazyRouteComponent(() => import('@/pages/dashboard/my-skills'), 'MySkillsPage', dashboardRouteOptions)
const SkillPublishPage = createLazyRouteComponent(() => import('@/pages/skills/publish'), 'SkillPublishPage', dashboardRouteOptions)
const SuiteCreatePage = createLazyRouteComponent(
  () => import('@/pages/dashboard/suite-editor'),
  'SuiteCreatePage',
  dashboardRouteOptions,
)
const SuiteEditPage = createLazyRouteComponent(
  () => import('@/pages/dashboard/suite-editor'),
  'SuiteEditPage',
  dashboardRouteOptions,
)
const SuiteVersionCreatePage = createLazyRouteComponent(
  () => import('@/pages/dashboard/suite-editor'),
  'SuiteVersionCreatePage',
  dashboardRouteOptions,
)
const MySuitesPage = createLazyRouteComponent(
  () => import('@/pages/dashboard/my-suites'),
  'MySuitesPage',
  dashboardRouteOptions,
)
const SuitePublishingTaskPage = createLazyRouteComponent(
  () => import('@/pages/dashboard/suite-publishing-task'),
  'SuitePublishingTaskPage',
  dashboardRouteOptions,
)
const SuiteManagementPage = createLazyRouteComponent(
  () => import('@/pages/dashboard/suite-management'),
  'SuiteManagementPage',
  dashboardRouteOptions,
)
const MyNamespacesPage = createLazyRouteComponent(
  () => import('@/pages/dashboard/my-namespaces'),
  'MyNamespacesPage',
  dashboardRouteOptions,
)
const NamespaceManagementPage = createLazyRouteComponent(() => import('@/pages/dashboard/namespace-management'), 'NamespaceManagementPage')
const NamespaceSettingsPage = createLazyRouteComponent(() => import('@/pages/dashboard/namespace-settings'), 'NamespaceSettingsPage')

const NamespaceMembersPage = createLazyRouteComponent(
  () => import('@/pages/dashboard/namespace-members'),
  'NamespaceMembersPage',
  dashboardRouteOptions,
)
const NamespaceReviewsPage = createLazyRouteComponent(
  () => import('@/pages/dashboard/namespace-reviews'),
  'NamespaceReviewsPage',
  dashboardRouteOptions,
)

const NamespaceReviewDetailPage = createLazyRouteComponent(
  () => import('@/pages/dashboard/review-detail'),
  'NamespaceReviewDetailPage',
  dashboardRouteOptions,
)
const GovernancePage = createLazyRouteComponent(() => import('@/pages/dashboard/governance'), 'GovernancePage', dashboardRouteOptions)

const ReviewsPage = createLazyRouteComponent(() => import('@/pages/dashboard/reviews'), 'ReviewsPage', dashboardRouteOptions)
const ReviewProgressPage = createLazyRouteComponent(
  () => import('@/pages/dashboard/review-progress'),
  'ReviewProgressPage',
  dashboardRouteOptions,
)
const ReportsPage = createRoleProtectedRouteComponent(
  () => import('@/pages/dashboard/reports'),
  'ReportsPage',
  ['SKILL_ADMIN', 'SUPER_ADMIN'],
  dashboardRouteOptions,
)
const ReviewDetailPage = createLazyRouteComponent(() => import('@/pages/dashboard/review-detail'), 'ReviewDetailPage', dashboardRouteOptions)
const PromotionsPage = createRoleProtectedRouteComponent(
  () => import('@/pages/dashboard/promotions'),
  'PromotionsPage',
  ['SKILL_ADMIN', 'SUPER_ADMIN'],
  dashboardRouteOptions,
)
const MyStarsPage = createLazyRouteComponent(() => import('@/pages/dashboard/stars'), 'MyStarsPage', dashboardRouteOptions)
const MySubscriptionsPage = createLazyRouteComponent(() => import('@/pages/dashboard/subscriptions'), 'MySubscriptionsPage', dashboardRouteOptions)
const NotificationsPage = createLazyRouteComponent(() => import('@/pages/notifications'), 'NotificationsPage')
const TokensPage = createLazyRouteComponent(() => import('@/pages/dashboard/tokens'), 'TokensPage', dashboardRouteOptions)
const CliAuthPage = createLazyRouteComponent(() => import('@/pages/cli-auth'), 'CliAuthPage')
const SecuritySettingsPage = createLazyRouteComponent(
  () => import('@/pages/settings/security'),
  'SecuritySettingsPage',
  dashboardRouteOptions,
)
const ProfileSettingsPage = createLazyRouteComponent(
  () => import('@/pages/settings/profile'),
  'ProfileSettingsPage',
  dashboardRouteOptions,
)
const NotificationSettingsPage = createLazyRouteComponent(
  () => import('@/pages/settings/notification-settings'),
  'NotificationSettingsPage',
  dashboardRouteOptions,
)
const AdminUsersPage = createRoleProtectedRouteComponent(
  () => import('@/pages/admin/users'),
  'AdminUsersPage',
  ['USER_ADMIN', 'SUPER_ADMIN'],
)
const AuditLogPage = createRoleProtectedRouteComponent(
  () => import('@/pages/admin/audit-log'),
  'AuditLogPage',
  ['AUDITOR', 'SUPER_ADMIN'],
)
const AdminLabelsPage = createRoleProtectedRouteComponent(
  () => import('@/pages/admin/labels'),
  'AdminLabelsPage',
  ['SUPER_ADMIN'],
)
const SystemConfigPage = createRoleProtectedRouteComponent(
  () => import('@/pages/admin/system-config'),
  'SystemConfigPage',
  ['SUPER_ADMIN'],
)
const AdminNamespacesPage = createRoleProtectedRouteComponent(
  () => import('@/pages/admin/namespaces'),
  'AdminNamespacesPage',
  ['SUPER_ADMIN'],
)
const AdminDownloadsPage = createRoleProtectedRouteComponent(
  () => import('@/pages/admin/downloads'),
  'AdminDownloadsPage',
  ['SUPER_ADMIN'],
)
const AdminDownloadDetailPage = createRoleProtectedRouteComponent(
  () => import('@/pages/admin/download-detail'),
  'AdminDownloadDetailPage',
  ['SUPER_ADMIN'],
)

function DefaultNotFound() {
  return (
    <div className="flex min-h-[40vh] items-center justify-center text-sm text-muted-foreground">
      Not Found
    </div>
  )
}

const rootRoute = createRootRoute({
  component: Layout,
  notFoundComponent: DefaultNotFound,
  errorComponent: RouteError,
})

const requireAuth = createRequireAuth(getCurrentUser)
const requireJoinAuth = createRequireAuth(getCurrentUser, '/join')
const redirectAuthenticated = createRedirectAuthenticated(getCurrentUser)

const landingRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/',
  component: LandingPage,
})

const loginRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'login',
  beforeLoad: redirectAuthenticated,
  validateSearch: (search: Record<string, unknown>): { returnTo?: string; reason?: string } => ({
    returnTo: isSafeAuthReturnTo(search.returnTo) ? search.returnTo : undefined,
    reason: typeof search.reason === 'string' ? search.reason : undefined,
  }),
  component: LoginPage,
})

const registerRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'register',
  validateSearch: (search: Record<string, unknown>) => ({
    returnTo: isSafeAuthReturnTo(search.returnTo) ? search.returnTo : '',
  }),
  component: RegisterPage,
})

const resetPasswordRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'reset-password',
  component: ResetPasswordPage,
})

const privacyRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'privacy',
  component: PrivacyPolicyPage,
})

const skillsMarketRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'skills',
  component: SkillsMarketPage,
  validateSearch: (search: Record<string, unknown>): { q: string; namespace?: string; label?: string; sort: string; page: number; starredOnly: boolean; tab?: 'suites' } => {
    return {
      q: normalizeSearchQuery(typeof search.q === 'string' ? search.q : ''),
      namespace: typeof search.namespace === 'string' && search.namespace ? search.namespace.replace(/^@/, '') : undefined,
      label: typeof search.label === 'string' && search.label ? search.label : undefined,
      sort: (search.sort as string) || 'newest',
      page: Number(search.page) || 0,
      starredOnly: search.starredOnly === true || search.starredOnly === 'true',
      // 技能市场页内的 Tab：SkillHub 为默认视图，地址里不留参数。
      tab: search.tab === 'suites' ? 'suites' : undefined,
    }
  },
})

const pluginsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/plugins',
  // 与 `/skills` 同形：关键词 / 排序 / 分页都进地址，落地形态固定为
  // `/plugins?q=&sort=newest&page=0`，直链、刷新与分享看到的是同一份结果。
  validateSearch: (search: Record<string, unknown>): PluginMarketSearch => ({
    q: normalizeSearchQuery(typeof search.q === 'string' ? search.q : ''),
    label: typeof search.label === 'string' && search.label ? search.label : undefined,
    sort: isPluginMarketSort(search.sort) ? search.sort : 'newest',
    page: typeof search.page === 'number' && Number.isSafeInteger(search.page) && search.page >= 0
      ? Math.min(search.page, 2147483647) : 0,
  }),
  component: PluginsPage,
})

const pluginDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/plugins/$namespace/$slug',
  // 与技能详情页同形：来源页随 returnTo 进地址，返回按钮据此原路回去；不合法值一律丢弃。
  validateSearch: (search: Record<string, unknown>): { returnTo?: string; version?: string } => ({
    version: typeof search.version === 'string' && search.version ? search.version : undefined,
    returnTo: typeof search.returnTo === 'string'
      && search.returnTo.startsWith('/')
      && !search.returnTo.startsWith('//')
      ? search.returnTo : undefined,
  }),
  component: PluginDetailPage,
})

/**
 * 套件目录已并入技能市场页的「套件」Tab，旧地址保留一次跳转。
 *
 * 历史的收藏、分享链接和外部引用仍然可用，且不会出现两份内容相同的页面。
 */
const suitesLegacyRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'suites',
  beforeLoad: () => {
    throw redirect({
      to: '/skills',
      search: { q: '', sort: 'newest', page: 0, starredOnly: false, tab: 'suites' },
      replace: true,
    })
  },
})

const suiteDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/suite/$namespace/$slug',
  validateSearch: (search: Record<string, unknown>): { version?: string } => ({
    version: typeof search.version === 'string' && search.version ? search.version : undefined,
  }),
  component: SuiteDetailPage,
})

const termsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'terms',
  component: TermsOfServicePage,
})

const namespaceRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/space/$namespace',
  beforeLoad: requireAuth,
  component: NamespacePage,
})

const joinRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'join',
  beforeLoad: requireJoinAuth,
  component: JoinPage,
})

const skillDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/space/$namespace/$slug',
  validateSearch: (search: Record<string, unknown>): { returnTo?: string; version?: string } => ({
    returnTo: typeof search.returnTo === 'string' && search.returnTo.startsWith('/') ? search.returnTo : undefined,
    version: typeof search.version === 'string' && search.version ? search.version : undefined,
  }),
  component: SkillDetailPage,
})

const skillVersionCompareRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: '/space/$namespace/$slug/compare',
  validateSearch: (search: Record<string, unknown>): { from: string; to: string } => ({
    from: typeof search.from === 'string' ? search.from : '',
    to: typeof search.to === 'string' ? search.to : '',
  }),
  component: SkillVersionComparePage,
})

const dashboardRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard',
  beforeLoad: requireAuth,
  component: DashboardPage,
})

const dashboardSkillsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/skills',
  beforeLoad: requireAuth,
  validateSearch: validateDashboardListSearch,
  component: MySkillsPage,
})

const myPluginsPageRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/plugins',
  beforeLoad: requireAuth,
  validateSearch: validateDashboardListSearch,
  component: MyPluginsPage,
})

const pluginPublishRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/plugins/publish',
  beforeLoad: requireAuth,
  // 与技能发布页同一套深链口径：`updatePlugin` / `updateName` / `visibility` 由「我的插件」的
  // 更新按钮带入，发布页据此进入"更新插件"模式并预填当前值。
  validateSearch: (search: Record<string, unknown>): {
    namespace?: string
    visibility?: string
    updateName?: string
    updatePlugin?: string
  } => ({
    namespace: typeof search.namespace === 'string' && search.namespace ? search.namespace : undefined,
    visibility: typeof search.visibility === 'string' && search.visibility ? search.visibility : undefined,
    updateName: typeof search.updateName === 'string' && search.updateName ? search.updateName : undefined,
    updatePlugin: typeof search.updatePlugin === 'string' && search.updatePlugin ? search.updatePlugin : undefined,
  }),
  component: PluginPublishPage,
})

const namespacePluginsPageRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/namespaces/$slug/plugins',
  beforeLoad: requireAuth,
  component: NamespacePluginsPage,
})

const skillPublishRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/skills/publish',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): {
    namespace?: string
    visibility?: string
    updateName?: string
    updateSkill?: string
    resubmitSkill?: string
    resubmitVersion?: string
  } => ({
    namespace: typeof search.namespace === 'string' && search.namespace ? search.namespace : undefined,
    visibility: typeof search.visibility === 'string' && search.visibility ? search.visibility : undefined,
    updateName: typeof search.updateName === 'string' && search.updateName ? search.updateName : undefined,
    updateSkill: typeof search.updateSkill === 'string' && search.updateSkill ? search.updateSkill : undefined,
    resubmitSkill: typeof search.resubmitSkill === 'string' && search.resubmitSkill
      ? search.resubmitSkill
      : undefined,
    resubmitVersion: typeof search.resubmitVersion === 'string' && search.resubmitVersion
      ? search.resubmitVersion
      : undefined,
  }),
  component: SkillPublishPage,
})

const dashboardSuiteCreateRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/suites/new',
  beforeLoad: requireAuth,
  component: SuiteCreatePage,
})

const dashboardSuitesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/suites',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): { tab?: 'suites' | 'publishing' } => ({
    tab: search.tab === 'publishing' ? 'publishing' : undefined,
  }),
  component: MySuitesPage,
})

const dashboardSuiteManagementRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/suites/$namespace/$slug',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): {
    version?: string
    tab?: 'members' | 'versions' | 'publishing'
  } => ({
    version: typeof search.version === 'string' && search.version ? search.version : undefined,
    tab: search.tab === 'members' || search.tab === 'versions' || search.tab === 'publishing'
      ? search.tab
      : undefined,
  }),
  component: SuiteManagementPage,
})

const dashboardSuitePublishingTaskRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/suites/publishing/$operationId',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): {
    suiteNamespace?: string
    suiteSlug?: string
    suiteVersion?: string
  } => ({
    suiteNamespace: typeof search.suiteNamespace === 'string' && search.suiteNamespace
      ? search.suiteNamespace
      : undefined,
    suiteSlug: typeof search.suiteSlug === 'string' && search.suiteSlug ? search.suiteSlug : undefined,
    suiteVersion: typeof search.suiteVersion === 'string' && search.suiteVersion ? search.suiteVersion : undefined,
  }),
  component: SuitePublishingTaskPage,
})

const dashboardSuiteEditRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/suites/$namespace/$slug/edit',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): { version: string } => ({
    version: typeof search.version === 'string' ? search.version : '',
  }),
  component: SuiteEditPage,
})

const dashboardSuiteVersionCreateRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/suites/$namespace/$slug/new-version',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): { sourceVersion?: string } => ({
    sourceVersion: typeof search.sourceVersion === 'string' && search.sourceVersion
      ? search.sourceVersion
      : undefined,
  }),
  component: SuiteVersionCreatePage,
})

const dashboardNamespacesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/namespaces',
  beforeLoad: requireAuth,
  component: MyNamespacesPage,
})

const dashboardNamespaceManagementRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/namespaces/$slug',
  beforeLoad: requireAuth,
  component: NamespaceManagementPage,
})

const dashboardNamespaceSettingsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/namespaces/$slug/settings',
  beforeLoad: requireAuth,
  component: NamespaceSettingsPage,
})

const dashboardNamespaceMembersRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/namespaces/$slug/members',
  beforeLoad: requireAuth,
  component: NamespaceMembersPage,
})

const dashboardNamespaceReviewsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/namespaces/$slug/reviews',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): { queue?: 'user' | 'sync' } => ({
    queue: search.queue === 'sync' ? 'sync' : undefined,
  }),
  component: NamespaceReviewsPage,
})


const dashboardGovernanceRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/governance',
  beforeLoad: requireAuth,
  component: GovernancePage,
})


const dashboardReviewsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/reviews',
  beforeLoad: requireAuth,
  validateSearch: validateReviewSearch,
  component: ReviewsPage,
})


const dashboardReviewProgressRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/review-progress',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): {
    status?: 'PENDING' | 'APPROVED' | 'REJECTED'
    type?: 'SKILL_VERSION' | 'SUITE_VERSION' | 'PLUGIN_VERSION'
    q?: string
    page?: number
  } => ({
    status: search.status === 'PENDING' || search.status === 'APPROVED' || search.status === 'REJECTED'
      ? search.status
      : undefined,
    type: search.type === 'SKILL_VERSION' || search.type === 'SUITE_VERSION' || search.type === 'PLUGIN_VERSION'
      ? search.type
      : undefined,
    q: typeof search.q === 'string' && search.q.trim() ? search.q.trim() : undefined,
    page: typeof search.page === 'number' && search.page > 0 ? search.page : undefined,
  }),
  component: ReviewProgressPage,
})

const dashboardReportsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/reports',
  beforeLoad: requireAuth,
  component: ReportsPage,
})

const dashboardReviewDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/reviews/$id',
  beforeLoad: requireAuth,
  validateSearch: validateReviewSearch,
  component: ReviewDetailPage,
})

const dashboardNamespaceReviewDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/namespaces/$slug/reviews/$id',
  beforeLoad: requireAuth,
  validateSearch: validateReviewSearch,
  component: NamespaceReviewDetailPage,
})

const dashboardPromotionsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/promotions',
  beforeLoad: requireAuth,
  component: PromotionsPage,
})

const dashboardStarsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/stars',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): { page?: number } => ({
    page: typeof search.page === 'number' && search.page > 0 ? search.page : undefined,
  }),
  component: MyStarsPage,
})

const dashboardSubscriptionsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/subscriptions',
  beforeLoad: requireAuth,
  validateSearch: (search: Record<string, unknown>): { page?: number } => ({
    page: typeof search.page === 'number' && search.page > 0 ? search.page : undefined,
  }),
  component: MySubscriptionsPage,
})

const notificationEmailBatchRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/notifications/email/$id',
  beforeLoad: requireAuth,
  component: createLazyRouteComponent(() => import('@/pages/notification-email-batch'), 'NotificationEmailBatchPage'),
})

const dashboardNotificationsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/notifications',
  beforeLoad: requireAuth,
  component: NotificationsPage,
})

const dashboardTokensRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/tokens',
  beforeLoad: requireAuth,
  component: TokensPage,
})

const cliAuthRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'cli/auth',
  component: CliAuthPage,
  validateSearch: (search: Record<string, unknown>): Record<string, string> => {
    // Preserve all CLI auth parameters - use empty string instead of undefined to prevent TanStack Router from removing them
    return {
      redirect_uri: typeof search.redirect_uri === 'string' ? search.redirect_uri : '',
      label_b64: typeof search.label_b64 === 'string' ? search.label_b64 : '',
      label: typeof search.label === 'string' ? search.label : '',
      state: typeof search.state === 'string' ? search.state : '',
    }
  },
})

const deviceAuthRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'device',
  component: DeviceAuthPage,
})

const settingsSecurityRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'settings/security',
  beforeLoad: requireAuth,
  component: SecuritySettingsPage,
})

const settingsProfileRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'settings/profile',
  beforeLoad: requireAuth,
  component: ProfileSettingsPage,
})

const settingsNotificationsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'settings/notifications',
  beforeLoad: requireAuth,
  component: NotificationSettingsPage,
})

const settingsAccountsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'settings/accounts',
  beforeLoad: async (ctx) => {
    await requireAuth(ctx)
    throw redirect({ to: '/settings/security' })
  },
})

const adminUsersRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'admin/users',
  beforeLoad: requireAuth,
  component: AdminUsersPage,
})

const DshAuditList = createRoleProtectedRouteComponent(
  () => import('@/pages/dashboard/dsh-audit/list'),
  'DshAuditList',
  ['AUDITOR', 'SUPER_ADMIN'],
  dashboardRouteOptions,
)
const DshAuditDetail = createRoleProtectedRouteComponent(
  () => import('@/pages/dashboard/dsh-audit/detail'),
  'DshAuditDetail',
  ['AUDITOR', 'SUPER_ADMIN'],
  dashboardRouteOptions,
)

const dshAuditListRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/dsh-audit',
  beforeLoad: requireAuth,
  component: DshAuditList,
})

const dshAuditDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'dashboard/dsh-audit/$id',
  beforeLoad: requireAuth,
  component: DshAuditDetail,
})

const adminAuditLogRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'admin/audit-log',
  beforeLoad: requireAuth,
  component: AuditLogPage,
})

const adminLabelsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'admin/labels',
  beforeLoad: requireAuth,
  component: AdminLabelsPage,
})

const systemConfigRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'admin/system-config',
  beforeLoad: requireAuth,
  component: SystemConfigPage,
})

const adminNamespacesRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'admin/namespaces',
  beforeLoad: requireAuth,
  component: AdminNamespacesPage,
})

const adminDownloadsRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'admin/downloads',
  beforeLoad: requireAuth,
  component: AdminDownloadsPage,
})

const adminDownloadDetailRoute = createRoute({
  getParentRoute: () => rootRoute,
  path: 'admin/downloads/$platformId',
  beforeLoad: requireAuth,
  component: AdminDownloadDetailPage,
})

const featuredRoute = createRoute({ getParentRoute: () => rootRoute, path: '/featured', component: FeaturedPage })
const recommendationTopicRoute = createRoute({ getParentRoute: () => rootRoute, path: '/topics/$topicId', component: RecommendationTopicPage })

const routeTree = rootRoute.addChildren([
  featuredRoute,
  recommendationTopicRoute,
  landingRoute,
  skillsMarketRoute,
  loginRoute,
  registerRoute,
  resetPasswordRoute,
  privacyRoute,
  pluginsRoute,
  pluginDetailRoute,
  suitesLegacyRoute,
  suiteDetailRoute,
  termsRoute,
  namespaceRoute,
  joinRoute,
  skillDetailRoute,
  skillVersionCompareRoute,
  dashboardRoute,
  dashboardSkillsRoute,
  myPluginsPageRoute,
  pluginPublishRoute,
  namespacePluginsPageRoute,
  skillPublishRoute,
  dashboardSuitesRoute,
  dashboardSuiteManagementRoute,
  dashboardSuitePublishingTaskRoute,
  dashboardSuiteCreateRoute,
  dashboardSuiteEditRoute,
  dashboardSuiteVersionCreateRoute,
  dashboardNamespacesRoute,
  dashboardNamespaceManagementRoute,
  dashboardNamespaceSettingsRoute,
  dashboardNamespaceMembersRoute,
  dashboardNamespaceReviewsRoute,
  dashboardNamespaceReviewDetailRoute,
  dashboardGovernanceRoute,
  dashboardReviewsRoute,
  dashboardReviewProgressRoute,
  dashboardReportsRoute,
  dashboardReviewDetailRoute,
  dashboardPromotionsRoute,
  dashboardStarsRoute,
  dashboardSubscriptionsRoute,
  dashboardNotificationsRoute,
  notificationEmailBatchRoute,
  dashboardTokensRoute,
  cliAuthRoute,
  deviceAuthRoute,
  settingsSecurityRoute,
  settingsProfileRoute,
  settingsNotificationsRoute,
  settingsAccountsRoute,
  adminUsersRoute,
  adminAuditLogRoute,
  dshAuditListRoute,
  dshAuditDetailRoute,
  adminLabelsRoute,
  systemConfigRoute,
  adminNamespacesRoute,
  adminDownloadsRoute,
  adminDownloadDetailRoute,
])

export const router = createRouter({
  routeTree,
  basepath: import.meta.env.BASE_URL,
  defaultNotFoundComponent: DefaultNotFound,
  defaultErrorComponent: RouteError,
})

declare module '@tanstack/react-router' {
  interface Register {
    router: typeof router
  }
}
