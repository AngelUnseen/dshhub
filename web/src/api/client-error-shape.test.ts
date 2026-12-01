import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const originalWindow = globalThis.window

function setMockWindow() {
  Object.defineProperty(globalThis, 'window', {
    configurable: true,
    writable: true,
    value: { __DSHHUB_RUNTIME_CONFIG__: undefined },
  })
}

vi.mock('@/i18n/config', () => ({
  default: { resolvedLanguage: 'en' },
}))

/**
 * 忠实复刻 `ApiError` 的六个字段（含 `errorCode` / `details`）：
 * 这里要验证的正是「信封 / 裸错误体」两种形状如何折成 `ApiError`，
 * 所以不能像 `client.test.ts` 那样只留四个字段。
 */
vi.mock('@/shared/lib/api-error', () => ({
  ApiError: class ApiError extends Error {
    status: number
    serverMessage?: string
    serverMessageKey?: string
    errorCode?: string
    details?: Record<string, unknown>
    constructor(
      message: string,
      status: number,
      serverMessage?: string,
      serverMessageKey?: string,
      errorCode?: string,
      details?: Record<string, unknown>,
    ) {
      super(message)
      this.status = status
      this.serverMessage = serverMessage
      this.serverMessageKey = serverMessageKey
      this.errorCode = errorCode
      this.details = details
    }
  },
  handleApiError: vi.fn(),
}))

import { fetchJson } from './client'

type Reply = { status: number; body: unknown }

function stubFetch({ status, body }: Reply) {
  const fetchMock = vi.fn().mockResolvedValue({
    ok: status >= 200 && status < 300,
    status,
    json: async () => body,
    headers: new Headers(),
    text: async () => JSON.stringify(body),
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

async function catchError(): Promise<Error & Record<string, unknown>> {
  try {
    await fetchJson('/api/v1/whatever', { method: 'POST' })
  } catch (error) {
    return error as Error & Record<string, unknown>
  }
  throw new Error('fetchJson must reject on a non-2xx response')
}

beforeEach(() => {
  setMockWindow()
})

afterEach(() => {
  vi.unstubAllGlobals()
  if (originalWindow) {
    Object.defineProperty(globalThis, 'window', { configurable: true, writable: true, value: originalWindow })
  } else {
    Reflect.deleteProperty(globalThis, 'window')
  }
})

describe('T04 response shapes: ApiResponse envelope vs bare PluginError (§7.3)', () => {
  /**
   * 回归保护：后端只对白名单码（`error.skill.version.exists`）回填 `errorCode`，
   * 于是**信封体也带 errorCode**。若把"带 errorCode"直接当成插件裸错误体，
   * 就会读不到 `message` 字段、把展示文案降级成 `HTTP 400`，本地化的 `msg` 反被丢掉。
   */
  it('keeps the localized msg when an ApiResponse envelope also carries errorCode', async () => {
    stubFetch({
      status: 400,
      body: {
        code: 400,
        msg: '版本已存在：1.0.0',
        data: null,
        timestamp: '2026-12-01T00:00:00Z',
        requestId: 'req-1',
        errorCode: 'error.skill.version.exists',
      },
    })

    const error = await catchError()

    // 文案仍然是服务端本地化后的 msg，不是 HTTP 400。
    expect(error.message).toBe('版本已存在：1.0.0')
    expect(error.serverMessage).toBe('版本已存在：1.0.0')
    // 判定依据是稳定码。
    expect(error.serverMessageKey).toBe('error.skill.version.exists')
    expect(error.errorCode).toBe('error.skill.version.exists')
    // 信封没有 details，不能凭空造一个。
    expect(error.details).toBeUndefined()
  })

  it('keeps the legacy fallback for envelopes without errorCode', async () => {
    stubFetch({
      status: 403,
      body: { code: 403, msg: '无权限', data: null, timestamp: '2026-12-01T00:00:00Z', requestId: 'req-2' },
    })

    const error = await catchError()

    expect(error.message).toBe('无权限')
    // 拿不到稳定码时退回旧行为（msg），不制造空值。
    expect(error.serverMessageKey).toBe('无权限')
    expect(error.errorCode).toBeUndefined()
  })

  it('folds a bare PluginError into ApiError with its errorCode and details intact', async () => {
    stubFetch({
      status: 409,
      body: {
        error: 'Conflict',
        errorCode: 'PLUGIN_CONFLICT_VERSION_EXISTS',
        message: '该版本已存在，请先在上游 npm 发布新版本后重新提交',
        details: { guidance: 'BUMP_VERSION', sourceType: 'npm', version: '1.0.0' },
      },
    })

    const error = await catchError()

    expect(error.message).toBe('该版本已存在，请先在上游 npm 发布新版本后重新提交')
    expect(error.status).toBe(409)
    expect(error.errorCode).toBe('PLUGIN_CONFLICT_VERSION_EXISTS')
    expect(error.serverMessageKey).toBe('PLUGIN_CONFLICT_VERSION_EXISTS')
    expect(error.details).toMatchObject({ guidance: 'BUMP_VERSION', sourceType: 'npm' })
  })

  it('falls back to the HTTP status when a bare PluginError has no message', async () => {
    stubFetch({ status: 503, body: { error: 'ServiceUnavailable', errorCode: 'PLUGIN_NPM_REGISTRY_UNREACHABLE' } })

    const error = await catchError()

    expect(error.message).toBe('HTTP 503')
    expect(error.errorCode).toBe('PLUGIN_NPM_REGISTRY_UNREACHABLE')
  })
})
