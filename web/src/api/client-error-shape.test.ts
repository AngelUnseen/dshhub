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
 * 这里要验证的正是「信封里的机器字段如何折成 `ApiError`」，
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

/**
 * 单一形状契约：错误体只有 `ApiResponse` 信封一种。
 *
 * 上一版这里还有第二条分支（裸 `PluginError`），两条路并存时，一个"带 errorCode 的信封"
 * 既满足裸体判据又满足信封判据，谁先命中就决定了文案与字段——这正是要消除的歧义。
 */
describe('error response shape: one ApiResponse envelope only', () => {
  it('keeps the localized msg when the envelope carries errorCode and details', async () => {
    stubFetch({
      status: 409,
      body: {
        code: 409,
        msg: '该版本已存在，请先在上游 npm 发布新版本后重新提交',
        data: null,
        timestamp: '2026-12-01T00:00:00Z',
        requestId: 'req-1',
        errorCode: 'PLUGIN_CONFLICT_VERSION_EXISTS',
        details: { guidance: 'BUMP_VERSION', sourceType: 'npm', version: '1.0.0' },
      },
    })

    const error = await catchError()

    // 文案仍然是服务端本地化后的 msg，不是 HTTP 409。
    expect(error.message).toBe('该版本已存在，请先在上游 npm 发布新版本后重新提交')
    expect(error.status).toBe(409)
    // 判定依据是稳定码；details 原样交给上游按码分支。
    expect(error.errorCode).toBe('PLUGIN_CONFLICT_VERSION_EXISTS')
    expect(error.serverMessageKey).toBe('PLUGIN_CONFLICT_VERSION_EXISTS')
    expect(error.details).toMatchObject({ guidance: 'BUMP_VERSION', sourceType: 'npm' })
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
    // 信封没有 details，不能凭空造一个。
    expect(error.details).toBeUndefined()
  })

  it('falls back to the HTTP status when the envelope has no translated msg', async () => {
    // 插件错误的服务端文案不保证存在（文案由前端按 errorCode 渲染）：msg 为 null 时
    // 只能回落到 HTTP 状态，绝不回显消息键。
    stubFetch({
      status: 503,
      body: {
        code: 503,
        msg: null,
        data: null,
        timestamp: '2026-12-01T00:00:00Z',
        requestId: 'req-3',
        errorCode: 'PLUGIN_NPM_REGISTRY_UNREACHABLE',
        details: { guidance: 'RETRY_LATER' },
      },
    })

    const error = await catchError()

    expect(error.message).toBe('HTTP 503')
    expect(error.errorCode).toBe('PLUGIN_NPM_REGISTRY_UNREACHABLE')
    expect(error.details).toMatchObject({ guidance: 'RETRY_LATER' })
  })

  it('no longer special-cases the retired bare PluginError body', async () => {
    // 后端已不再返回裸错误体；万一是旧版服务端，也只能拿到 HTTP 状态兜底，
    // 不会再把它的 errorCode 当成稳定码喂给按码分支的调用方。
    stubFetch({
      status: 409,
      body: {
        error: 'Conflict',
        errorCode: 'PLUGIN_CONFLICT_VERSION_EXISTS',
        message: '该版本已存在',
        details: { guidance: 'BUMP_VERSION' },
      },
    })

    const error = await catchError()

    expect(error.message).toBe('HTTP 409')
    expect(error.errorCode).toBeUndefined()
    expect(error.details).toBeUndefined()
  })
})
