import i18n from '@/i18n/config'
import { toast } from './toast'
import { withBasePath } from './base-path'

const ACCOUNT_DISABLED_REASON = 'accountDisabled'

function resolveLocalizedMessage(message?: string): string | undefined {
  if (!message) {
    return undefined
  }

  return i18n.exists(message) ? i18n.t(message) : message
}

export class ApiError extends Error {
  constructor(
    message: string,
    public status: number,
    public serverMessage?: string,
    public serverMessageKey?: string,
    /**
     * 稳定错误码：统一取自 `ApiResponse.errorCode`（本地化领域异常携带的稳定码，
     * 插件市场与技能侧同一来源）。分支判断只许用它，不许用文案（design §16 S22）。
     */
    public errorCode?: string,
    /** 机器可读上下文：`ApiResponse.details`（`reasonCode`、限额、包名等）。 */
    public details?: Record<string, unknown>,
  ) {
    super(resolveLocalizedMessage(message) || message)
    this.name = 'ApiError'
    this.serverMessage = resolveLocalizedMessage(serverMessage) || serverMessage
    this.serverMessageKey = serverMessageKey
  }
}

/**
 * 服务端本地化的失败原文，**仅 4xx 且确实下发了 `msg`** 时返回。
 *
 * <p>为什么不用 `error.message`：{@code fetchJson} 在响应体没有 `msg` 时会把
 * `message` 填成 `HTTP 400` 这类传输层占位符，展示出来等于换了个说法的「未知错误」。
 * `serverMessage` 只承载信封里真正下发的 `msg`，没有就是 `undefined`（与全局
 * {@link handleApiError} 取的是同一个字段）。
 *
 * <p>为什么限 4xx：4xx 的那句话是给作者看的下一步依据（缺清单 / 语法错 / 字段冲突）；
 * 5xx 的措辞是服务端内部语义，展示出来会被误读成「我的包写错了」。
 *
 * <p>**只用于展示**，不参与任何分支判定——分类与动作一律走 `errorCode`（S22）。
 */
export function displayableServerMessage(error: unknown): string | undefined {
  if (!(error instanceof ApiError)) {
    return undefined
  }
  if (error.status < 400 || error.status >= 500) {
    return undefined
  }
  return error.serverMessage && error.serverMessage.length > 0 ? error.serverMessage : undefined
}

function isAccountDisabledError(error: ApiError): boolean {
  const accountDisabledMessages = [
    i18n.t('error.auth.local.accountDisabled'),
    i18n.getFixedT('en')('error.auth.local.accountDisabled'),
    i18n.getFixedT('ko')('error.auth.local.accountDisabled'),
    i18n.getFixedT('ru')('error.auth.local.accountDisabled'),
    i18n.getFixedT('zh')('error.auth.local.accountDisabled'),
  ]
  const normalizedServerMessage = (error.serverMessage ?? '').toLowerCase()
  const normalizedMessage = error.message.toLowerCase()

  return error.serverMessageKey === 'error.auth.local.accountDisabled'
    || error.serverMessage === 'error.auth.local.accountDisabled'
    || accountDisabledMessages.includes(error.serverMessage ?? '')
    || accountDisabledMessages.includes(error.message)
    || normalizedServerMessage.includes('disabled')
    || normalizedMessage.includes('disabled')
    || (error.serverMessage ?? '').includes('禁用')
    || error.message.includes('禁用')
    || (error.serverMessage ?? '').toLowerCase().includes('отключ')
    || error.message.toLowerCase().includes('отключ')
}

export function handleApiError(error: unknown): void {
  if (!(error instanceof ApiError)) {
    toast.error(i18n.t('apiError.unknown'))
    return
  }

  const { status } = error

  if (status === 0) {
    toast.error(i18n.t('apiError.networkError'))
    return
  }

  if (status === 401) {
    if (isAccountDisabledError(error)) {
      window.location.href = withBasePath(`/login?reason=${ACCOUNT_DISABLED_REASON}`)
      return
    }
    toast.error(i18n.t('apiError.unauthorized'))
    window.location.href = withBasePath('/login')
    return
  }

  if (status === 403) {
    toast.error(i18n.t('apiError.forbidden'))
    return
  }

  if (status === 404) {
    toast.error(i18n.t('apiError.notFound'))
    return
  }

  if (status >= 500) {
    toast.error(i18n.t('apiError.serverError'))
    return
  }

  // For other errors, show the server message if available
  toast.error(error.serverMessage || i18n.t('apiError.unknown'))
}
