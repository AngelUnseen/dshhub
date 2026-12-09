import { describe, expect, it } from 'vitest'
import { pluginIndexUrl } from './plugin-index-url'

describe('pluginIndexUrl', () => {
  it('根路径部署：源站 + /dsh/index.json', () => {
    expect(pluginIndexUrl('https://hub.example.com', '/'))
      .toBe('https://hub.example.com/dsh/index.json')
  })

  it('带端口的源站原样保留（内网 IP、localhost 都要能访问）', () => {
    expect(pluginIndexUrl('http://localhost:3000', '/'))
      .toBe('http://localhost:3000/dsh/index.json')
    expect(pluginIndexUrl('http://10.0.0.8:8088', '/'))
      .toBe('http://10.0.0.8:8088/dsh/index.json')
  })

  it('子路径部署：base path 拼在源站与 /dsh/ 之间（nginx 会把前缀 rewrite 掉）', () => {
    expect(pluginIndexUrl('https://hub.example.com', '/dshhub/'))
      .toBe('https://hub.example.com/dshhub/dsh/index.json')
  })

  it('base path 没有尾斜杠、源站有多余尾斜杠，都不产生双斜杠', () => {
    expect(pluginIndexUrl('https://hub.example.com/', '/dshhub'))
      .toBe('https://hub.example.com/dshhub/dsh/index.json')
  })
})
