import { describe, expect, it } from 'vitest'
import { pluginIndexUrl } from './plugin-index-url'

describe('pluginIndexUrl 索引源地址', () => {
  it('按传入的源站（域名或 IP）拼出固定路径', () => {
    expect(pluginIndexUrl('https://hub.example.com')).toBe('https://hub.example.com/dsh/index.json')
    expect(pluginIndexUrl('http://127.0.0.1:3000')).toBe('http://127.0.0.1:3000/dsh/index.json')
  })

  it('源站自带结尾斜杠时不产生双斜杠', () => {
    expect(pluginIndexUrl('https://hub.example.com/')).toBe('https://hub.example.com/dsh/index.json')
  })
})
