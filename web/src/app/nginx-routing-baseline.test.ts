import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'

/**
 * 回归保护 2（激活任务 T06）。
 * 一个配置测试同时断言三件事：SPA fallback 仍为 /plugins 与 /dashboard/plugins 返回 index.html；
 * /api/ 代理保持不变；/dsh/ 由更高优先级的 ^~ location 捕获且不产生任何重定向。
 */

const template = readFileSync('nginx.conf.template', 'utf8')

function locationBlock(prefix: string): string {
  const start = template.indexOf(prefix)
  expect(start, `missing location ${prefix}`).toBeGreaterThanOrEqual(0)
  const open = template.indexOf('{', start)
  let depth = 0
  for (let index = open; index < template.length; index += 1) {
    if (template[index] === '{') depth += 1
    if (template[index] === '}') {
      depth -= 1
      if (depth === 0) return template.slice(start, index + 1)
    }
  }
  throw new Error(`unterminated location ${prefix}`)
}

describe('regression guard 2: nginx fallback and proxy baseline (activation T06)', () => {
  it('keeps the SPA fallback serving index.html', () => {
    const root = locationBlock('location / {')
    expect(root).toContain('try_files $uri $uri/ /index.html')
    expect(root).toContain('add_header Cache-Control "no-cache, must-revalidate" always')
  })

  it('keeps the existing /api/ proxy directives unchanged', () => {
    const api = locationBlock('location /api/ {')
    expect(api).toContain('proxy_pass $dshhub_api_upstream')
    // Client installers are uploaded through this location; its limit must cover
    // the 500MB backend cap while the server-level 100M default stays in place.
    expect(api).toContain('client_max_body_size 520M')
    for (const header of [
      'Host $dshhub_forwarded_host',
      'Forwarded ""',
      'X-Forwarded-Host $dshhub_forwarded_host',
      'X-Forwarded-Port ""',
      'X-Real-IP $remote_addr',
      'X-Forwarded-For $proxy_add_x_forwarded_for',
      'X-Forwarded-Proto $proxy_x_forwarded_proto',
      'X-Forwarded-Prefix $dshhub_forwarded_prefix',
    ]) {
      expect(api, `missing proxy header ${header}`).toContain(header)
    }
  })

  it('routes /dsh/ to the backend via ^~ without rewrite or redirect', () => {
    const dsh = locationBlock('location ^~ /dsh/ {')
    expect(dsh).toContain('proxy_pass $dshhub_api_upstream')
    expect(dsh).toContain('proxy_set_header Cookie ""')
    expect(dsh).toContain('proxy_set_header X-Forwarded-Prefix $dshhub_forwarded_prefix')
    expect(dsh).not.toMatch(/\brewrite\b|return\s+30[12378]/)
  })

  it('keeps /dsh/ ahead of the SPA fallback in the config', () => {
    expect(template.indexOf('location ^~ /dsh/ {')).toBeLessThan(template.indexOf('location / {'))
  })
})
