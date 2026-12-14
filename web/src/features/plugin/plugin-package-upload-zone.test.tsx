/** @vitest-environment jsdom */

import { createElement } from 'react'
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { PluginPackageUploadZone, isPluginPackageFileName } from './plugin-package-upload-zone'

afterEach(() => { cleanup() })

function transfer(files: File[]) {
  return {
    files,
    items: files.map(file => ({ kind: 'file', type: file.type, getAsFile: () => file })),
    types: ['Files'],
  }
}

describe('PluginPackageUploadZone', () => {
  it('accepts the tarball npm pack produces', () => {
    expect(isPluginPackageFileName('scb-dshhub-dsh-0.6.4.tgz')).toBe(true)
    expect(isPluginPackageFileName('scb-dshhub-dsh-0.6.4.tar.gz')).toBe(true)
  })

  it('rejects zip and non-package files locally', () => {
    // `.zip` 服务端也会拒（PLUGIN_PACKAGE_TGZ_REQUIRED）；本地先拦，省掉一次无意义的上传。
    expect(isPluginPackageFileName('built.zip')).toBe(false)
    // 源码目录里的常见文件：判据是"这不是一个包"。
    expect(isPluginPackageFileName('package.json')).toBe(false)
    expect(isPluginPackageFileName('bun.lock')).toBe(false)
    expect(isPluginPackageFileName('lib')).toBe(false)
  })

  it('hands a dropped tgz to the caller unchanged', async () => {
    const onFileSelect = vi.fn()
    render(createElement(PluginPackageUploadZone, { onFileSelect }))
    const file = new File(['tgz-bytes'], 'scb-dshhub-dsh-0.6.4.tgz', { type: 'application/gzip' })

    await act(async () => {
      fireEvent.drop(screen.getByRole('button', { name: 'plugin.submit.upload.dragHint' }), { dataTransfer: transfer([file]) })
    })

    expect(onFileSelect).toHaveBeenCalledTimes(1)
    expect(onFileSelect.mock.calls[0][0]).toBe(file)
  })

  it('refuses a dropped directory instead of packaging it', async () => {
    // 插件页没有「选文件夹」入口，拖文件夹也必须当场拒绝：
    // 打包进去的 lockfile 会被平台判成源码树，等到那时候才知道原因是浪费作者的一次上传。
    const onFileSelect = vi.fn()
    render(createElement(PluginPackageUploadZone, { onFileSelect }))
    const getAsFile = vi.fn()
    const dataTransfer = {
      types: ['Files'],
      files: [],
      items: [{ kind: 'file', webkitGetAsEntry: () => ({ isDirectory: true }), getAsFile }],
    }

    await act(async () => {
      fireEvent.drop(screen.getByRole('button', { name: 'plugin.submit.upload.dragHint' }), { dataTransfer })
    })

    expect(screen.getByRole('alert').textContent).toBe('plugin.submit.upload.errors.folderNotSupported')
    expect(onFileSelect).not.toHaveBeenCalled()
    expect(getAsFile).not.toHaveBeenCalled()
  })

  it('refuses more than one file rather than publishing the first one', async () => {
    const onFileSelect = vi.fn()
    render(createElement(PluginPackageUploadZone, { onFileSelect }))
    const files = [
      new File(['a'], 'a.tgz', { type: 'application/gzip' }),
      new File(['b'], 'b.tgz', { type: 'application/gzip' }),
    ]

    await act(async () => {
      fireEvent.drop(screen.getByRole('button', { name: 'plugin.submit.upload.dragHint' }), { dataTransfer: transfer(files) })
    })

    expect(screen.getByRole('alert').textContent).toBe('plugin.submit.upload.errors.singleFile')
    expect(onFileSelect).not.toHaveBeenCalled()
  })

  it('refuses a .zip locally instead of letting the server reject it', async () => {
    // 同一条结论服务端也会给（PLUGIN_PACKAGE_TGZ_REQUIRED），但没必要让作者先传几 MB 才知道。
    const onFileSelect = vi.fn()
    render(createElement(PluginPackageUploadZone, { onFileSelect }))

    await act(async () => {
      fireEvent.drop(screen.getByRole('button', { name: 'plugin.submit.upload.dragHint' }), {
        dataTransfer: transfer([new File(['PK'], 'built.zip', { type: 'application/zip' })]),
      })
    })

    expect(screen.getByRole('alert').textContent).toBe('plugin.submit.upload.errors.packageRequired')
    expect(onFileSelect).not.toHaveBeenCalled()
  })

  it('reports a wrong file type without calling the caller', async () => {
    const onFileSelect = vi.fn()
    render(createElement(PluginPackageUploadZone, { onFileSelect }))

    await act(async () => {
      fireEvent.drop(screen.getByRole('button', { name: 'plugin.submit.upload.dragHint' }), {
        dataTransfer: transfer([new File(['{}'], 'package.json', { type: 'application/json' })]),
      })
    })

    expect(screen.getByRole('alert').textContent).toBe('plugin.submit.upload.errors.packageRequired')
    expect(onFileSelect).not.toHaveBeenCalled()
  })
})
