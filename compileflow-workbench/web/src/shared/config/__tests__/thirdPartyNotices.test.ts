import { createHash } from 'node:crypto'
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'

import type { Plugin } from 'vite'
import { afterEach, describe, expect, it } from 'vitest'

import { createThirdPartyNotices } from '../../../../thirdPartyNotices'

interface Asset {
  fileName: string
  source: string | Buffer
}

const directories: string[] = []
const license = Buffer.from(
  'Copyright Example Authors\r\nPermission is granted to use this fixture.\r\n'
)

function fixture(): string {
  const root = mkdtempSync(path.join(tmpdir(), 'cf-notice-test-'))
  directories.push(root)
  return root
}

function file(root: string, relative: string, bytes: string | Buffer): string {
  const destination = path.join(root, relative)
  mkdirSync(path.dirname(destination), { recursive: true })
  writeFileSync(destination, bytes)
  return destination
}

function dependency(root: string, name: string, withLicense = true): string {
  const packageRoot = path.join(root, 'node_modules', name)
  file(packageRoot, 'package.json', JSON.stringify({ name, version: '1.0.0' }))
  file(packageRoot, 'index.js', 'export const value = 1')
  if (withLicense) file(packageRoot, 'LICENSE', license)
  return packageRoot
}

function invoke(
  plugin: Plugin,
  hook: 'buildStart' | 'generateBundle',
  assets: Asset[],
  ...args: unknown[]
): void {
  const handler = plugin[hook]
  if (!handler) return
  const callback = typeof handler === 'function' ? handler : handler.handler
  const call = callback as (this: unknown, ...values: unknown[]) => unknown
  call.apply({ emitFile: (asset: Asset) => assets.push(asset) }, args)
}

function bundle(...ids: string[]): Record<string, unknown> {
  return {
    'entry.js': {
      type: 'chunk',
      modules: Object.fromEntries(ids.map((id) => [id, { renderedLength: 0 }])),
    },
  }
}

function emitted(assets: Asset[], name: string): Buffer {
  const item = assets.find((asset) => asset.fileName === name)
  if (!item) throw new Error(`Missing emitted asset ${name}`)
  return Buffer.from(item.source)
}

function index(assets: Asset[]): {
  packages: Array<{
    name: string
    version: string
    roles: string[]
    files: Array<{ file: string; offset: number; bytes: number; sha256: string }>
  }>
  assets: Array<{ file: string }>
} {
  return JSON.parse(emitted(assets, 'THIRD_PARTY_NOTICES.json').toString())
}

afterEach(() => {
  for (const directory of directories.splice(0)) rmSync(directory, { recursive: true, force: true })
})

describe('third-party distribution notices', () => {
  it('retains own, nested and third-party notice bytes, including extracted CSS modules', () => {
    const root = fixture()
    const alpha = dependency(root, '@example/alpha')
    const runtime = dependency(root, 'vite')
    const nested = Buffer.from('A vendored dependency license\r\nCopyright Vendored Authors\r\n')
    file(alpha, 'ThirdPartyNotices.txt', nested)
    file(alpha, 'vendor/COPYING.txt', nested)
    file(alpha, 'CopyrightOutlined.js', 'not a license')
    file(alpha, 'lib/Notice.js', 'notice component code')
    file(alpha, 'copyright.svg', '<svg>copyright icon</svg>')
    file(root, 'public/fonts/OFL.txt', 'Font copyright\nSIL OPEN FONT LICENSE\n')
    const notices = createThirdPartyNotices(root, [runtime])
    const assets: Asset[] = []
    invoke(notices.main, 'buildStart', assets)
    invoke(
      notices.main,
      'generateBundle',
      assets,
      {},
      bundle(path.join(alpha, 'index.js'), '\0vite/preload-helper.js')
    )
    const info = index(assets)
    const text = emitted(assets, 'THIRD_PARTY_NOTICES.txt')
    const component = info.packages.find((entry) => entry.name === '@example/alpha')!
    expect(component.files.map((entry) => entry.file)).toEqual([
      'LICENSE',
      'ThirdPartyNotices.txt',
      'vendor/COPYING.txt',
    ])
    for (const entry of component.files) {
      const original = readFileSync(path.join(alpha, entry.file))
      expect(text.subarray(entry.offset, entry.offset + entry.bytes)).toEqual(original)
      expect(entry.sha256).toBe(createHash('sha256').update(original).digest('hex'))
    }
    expect(info.assets).toEqual([expect.objectContaining({ file: 'fonts/OFL.txt' })])
    expect(text.includes(Buffer.from('CopyrightOutlined'))).toBe(false)
    expect(info.packages.find((entry) => entry.name === 'vite')?.roles).toContain(
      'generated-runtime'
    )
  })

  it('accumulates multiple workers without emitting duplicate assets and resets only on a new main build', () => {
    const root = fixture()
    const alpha = dependency(root, 'alpha')
    const beta = dependency(root, 'beta')
    const gamma = dependency(root, 'gamma')
    const notices = createThirdPartyNotices(root, [])
    const workerAssets: Asset[] = []
    const mainAssets: Asset[] = []
    invoke(notices.main, 'buildStart', mainAssets)
    const first = notices.worker()
    const second = notices.worker()
    invoke(first, 'buildStart', workerAssets)
    invoke(first, 'generateBundle', workerAssets, {}, bundle(path.join(beta, 'index.js')))
    invoke(second, 'buildStart', workerAssets)
    invoke(second, 'generateBundle', workerAssets, {}, bundle(path.join(gamma, 'index.js')))
    invoke(notices.main, 'generateBundle', mainAssets, {}, bundle(path.join(alpha, 'index.js')))
    expect(workerAssets).toEqual([])
    expect(index(mainAssets).packages.map((entry) => [entry.name, entry.roles])).toEqual([
      ['alpha', ['main']],
      ['beta', ['worker']],
      ['gamma', ['worker']],
    ])
    const next: Asset[] = []
    invoke(notices.main, 'buildStart', next)
    invoke(notices.main, 'generateBundle', next, {}, bundle(path.join(alpha, 'index.js')))
    expect(index(next).packages.map((entry) => entry.name)).toEqual(['alpha'])
  })

  it('rejects a missing package license even when another dependency or nested vendor is licensed', () => {
    const root = fixture()
    const alpha = dependency(root, 'alpha')
    const missing = dependency(root, 'missing', false)
    file(missing, 'vendor/LICENSE', license)
    const notices = createThirdPartyNotices(root, [])
    const assets: Asset[] = []
    invoke(notices.main, 'buildStart', assets)
    expect(() =>
      invoke(
        notices.main,
        'generateBundle',
        assets,
        {},
        bundle(path.join(alpha, 'index.js'), path.join(missing, 'index.js'))
      )
    ).toThrow('Missing own license text for bundled package missing@1.0.0')
    expect(assets).toEqual([])
  })

  it('rejects empty license text and unknown virtual module ownership', () => {
    const root = fixture()
    const alpha = dependency(root, 'alpha')
    file(alpha, 'LICENSE', '\r\n ')
    const notices = createThirdPartyNotices(root, [])
    const assets: Asset[] = []
    invoke(notices.main, 'buildStart', assets)
    expect(() =>
      invoke(notices.main, 'generateBundle', assets, {}, bundle(path.join(alpha, 'index.js')))
    ).toThrow('Empty third-party notice')
    invoke(notices.main, 'buildStart', assets)
    expect(() =>
      invoke(notices.main, 'generateBundle', assets, {}, bundle('\0unknown-plugin:helper'))
    ).toThrow('Unattributed bundled module')
    expect(assets).toEqual([])
  })

  it('requires attribution for injected Vite runtime helpers', () => {
    const notices = createThirdPartyNotices(fixture(), [])
    const assets: Asset[] = []
    invoke(notices.main, 'buildStart', assets)
    expect(() =>
      invoke(notices.main, 'generateBundle', assets, {}, bundle('\0vite/preload-helper.js'))
    ).toThrow('Missing Vite runtime notice attribution')
    expect(assets).toEqual([])
  })

  it('keeps output independent of absolute checkout paths and module traversal order', () => {
    function output(reverse: boolean): Asset[] {
      const root = fixture()
      const alpha = dependency(root, 'alpha')
      const beta = dependency(root, 'beta')
      const notices = createThirdPartyNotices(root, [])
      const assets: Asset[] = []
      invoke(notices.main, 'buildStart', assets)
      const ids = [path.join(alpha, 'index.js'), path.join(beta, 'index.js')]
      invoke(notices.main, 'generateBundle', assets, {}, bundle(...(reverse ? ids.reverse() : ids)))
      for (const asset of assets) {
        expect(Buffer.from(asset.source).toString()).not.toContain(root)
        expect(Buffer.from(asset.source).toString()).not.toContain('node_modules')
      }
      return assets
    }
    expect(output(false)).toEqual(output(true))
  })

  it('requires Sora OFL text even when unrelated public notices exist', () => {
    const root = fixture()
    file(root, 'public/fonts/sora-latin.woff2', 'font bytes')
    file(root, 'public/NOTICE.txt', license)
    const notices = createThirdPartyNotices(root, [])
    const assets: Asset[] = []
    invoke(notices.main, 'buildStart', assets)
    expect(() => invoke(notices.main, 'generateBundle', assets, {}, bundle())).toThrow(
      'Missing Sora font license text'
    )
    file(root, 'public/fonts/OFL.txt', ' \n')
    expect(() => invoke(notices.main, 'generateBundle', assets, {}, bundle())).toThrow(
      'Empty third-party notice'
    )
    expect(assets).toEqual([])
    file(root, 'public/fonts/OFL.txt', license)
    invoke(notices.main, 'generateBundle', assets, {}, bundle())
    expect(index(assets).assets.map((entry) => entry.file)).toContain('fonts/OFL.txt')
  })

  it('binds asset attribution to unchanged package and emitted asset bytes', () => {
    const root = fixture()
    const alpha = dependency(root, 'alpha')
    const font = Buffer.from('unmodified font fixture bytes')
    file(alpha, 'font.ttf', font)
    file(root, 'licenses/font.txt', license)
    file(
      root,
      'licenses/sources.json',
      JSON.stringify({
        'alpha@1.0.0': [
          {
            file: 'font.txt',
            originalFile: 'LICENSE',
            source: 'https://example.com/exact-commit/LICENSE',
            sha256: createHash('sha256').update(license).digest('hex'),
            asset: {
              name: 'Example font',
              attribution: 'Example authors',
              license: 'https://creativecommons.org/licenses/by/4.0/',
              file: 'font.ttf',
              source: 'https://example.com/exact-commit/font.ttf',
              sha256: createHash('sha256').update(font).digest('hex'),
            },
          },
        ],
      })
    )
    const notices = createThirdPartyNotices(root, [])
    const assets: Asset[] = []
    const output = {
      ...bundle(path.join(alpha, 'index.js')),
      'font.ttf': { type: 'asset', source: font },
    }
    invoke(notices.main, 'buildStart', assets)
    invoke(notices.main, 'generateBundle', assets, {}, output)
    expect(emitted(assets, 'THIRD_PARTY_NOTICES.txt').toString()).toContain(
      'Unmodified asset: Example font — font.ttf'
    )
    expect(() =>
      invoke(notices.main, 'generateBundle', [], {}, bundle(path.join(alpha, 'index.js')))
    ).toThrow('asset mismatch')
    file(alpha, 'font.ttf', 'modified font')
    expect(() => invoke(notices.main, 'generateBundle', [], {}, output)).toThrow('asset mismatch')
    file(alpha, 'font.ttf', font)
    rmSync(path.join(alpha, 'LICENSE'))
    expect(() => invoke(notices.main, 'generateBundle', [], {}, output)).toThrow(
      'Missing own license text'
    )
  })

  it('rejects unused exact-version supplement entries even when the package has its own license', () => {
    const root = fixture()
    const alpha = dependency(root, 'alpha')
    file(root, 'licenses/alpha.txt', license)
    file(
      root,
      'licenses/sources.json',
      JSON.stringify({
        'alpha@2.0.0': [
          {
            file: 'alpha.txt',
            originalFile: 'LICENSE',
            source: 'https://example.com/exact-commit/LICENSE',
            sha256: createHash('sha256').update(license).digest('hex'),
          },
        ],
      })
    )
    const notices = createThirdPartyNotices(root, [])
    const assets: Asset[] = []
    invoke(notices.main, 'buildStart', assets)
    expect(() =>
      invoke(notices.main, 'generateBundle', assets, {}, bundle(path.join(alpha, 'index.js')))
    ).toThrow('Unused supplemental notices: alpha@2.0.0')
    expect(assets).toEqual([])
  })

  it('binds an extracted license to the exact installed source bytes', () => {
    const root = fixture()
    const alpha = dependency(root, 'alpha', false)
    const prefix = Buffer.from('Package usage\n\n## License\n')
    const original = Buffer.concat([prefix, license])
    file(alpha, 'README.md', original)
    file(root, 'licenses/alpha.txt', license)
    file(
      root,
      'licenses/sources.json',
      JSON.stringify({
        'alpha@1.0.0': [
          {
            file: 'alpha.txt',
            originalFile: 'README.md',
            source: 'https://example.com/exact-commit/README.md',
            sha256: createHash('sha256').update(license).digest('hex'),
            excerpt: {
              start: prefix.length,
              end: original.length,
              sourceSha256: createHash('sha256').update(original).digest('hex'),
            },
          },
        ],
      })
    )
    const notices = createThirdPartyNotices(root, [])
    const assets: Asset[] = []
    invoke(notices.main, 'buildStart', assets)
    invoke(notices.main, 'generateBundle', assets, {}, bundle(path.join(alpha, 'index.js')))
    expect(emitted(assets, 'THIRD_PARTY_NOTICES.txt').includes(license)).toBe(true)
    file(alpha, 'README.md', Buffer.concat([Buffer.from('changed'), original]))
    expect(() =>
      invoke(notices.main, 'generateBundle', [], {}, bundle(path.join(alpha, 'index.js')))
    ).toThrow('excerpt mismatch')
  })

  it('permits explicitly excluded supplemental identities only when they are not bundled', () => {
    const root = fixture()
    const alpha = dependency(root, 'alpha')
    const beta = dependency(root, 'beta', false)
    file(root, 'licenses/sources.json', JSON.stringify({ 'beta@1.0.0': [] }))
    const excluded = createThirdPartyNotices(root, [], ['beta@1.0.0'])
    invoke(excluded.main, 'buildStart', [])
    const assets: Asset[] = []
    invoke(excluded.main, 'generateBundle', assets, {}, bundle(path.join(alpha, 'index.js')))
    expect(index(assets).packages.map((item) => item.name)).toEqual(['alpha'])
    expect(() =>
      invoke(excluded.main, 'generateBundle', [], {}, bundle(path.join(beta, 'index.js')))
    ).toThrow('Missing own license')

    const strict = createThirdPartyNotices(root, [])
    invoke(strict.main, 'buildStart', [])
    expect(() =>
      invoke(strict.main, 'generateBundle', [], {}, bundle(path.join(alpha, 'index.js')))
    ).toThrow('Unused supplemental notices: beta@1.0.0')
  })

  it('requires exact supplemental version, original text hash and confined relative files', () => {
    const root = fixture()
    const alpha = dependency(root, 'alpha', false)
    const text = Buffer.from('Copyright Upstream Authors\nPermission is granted by upstream.\n')
    const source = {
      file: 'alpha.txt',
      originalFile: 'LICENSE',
      source: 'https://example.com/exact-commit/LICENSE',
      sha256: createHash('sha256').update(text).digest('hex'),
    }
    file(root, 'licenses/alpha.txt', text)
    file(root, 'licenses/sources.json', JSON.stringify({ 'alpha@1.0.0': [source] }))
    const notices = createThirdPartyNotices(root, [])
    const assets: Asset[] = []
    invoke(notices.main, 'buildStart', assets)
    invoke(notices.main, 'generateBundle', assets, {}, bundle(path.join(alpha, 'index.js')))
    expect(emitted(assets, 'THIRD_PARTY_NOTICES.txt').includes(text)).toBe(true)
    file(root, 'licenses/alpha.txt', 'different text')
    expect(() =>
      invoke(notices.main, 'generateBundle', [], {}, bundle(path.join(alpha, 'index.js')))
    ).toThrow('provenance mismatch')
    file(root, 'licenses/alpha.txt', text)
    file(root, 'licenses/sources.json', JSON.stringify({ 'alpha@2.0.0': [source] }))
    const otherVersion = createThirdPartyNotices(root, [])
    invoke(otherVersion.main, 'buildStart', [])
    expect(() =>
      invoke(otherVersion.main, 'generateBundle', [], {}, bundle(path.join(alpha, 'index.js')))
    ).toThrow('Missing own license')
    file(
      root,
      'licenses/sources.json',
      JSON.stringify({ 'alpha@1.0.0': [{ ...source, file: '../outside.txt' }] })
    )
    const escaped = createThirdPartyNotices(root, [])
    invoke(escaped.main, 'buildStart', [])
    expect(() =>
      invoke(escaped.main, 'generateBundle', [], {}, bundle(path.join(alpha, 'index.js')))
    ).toThrow('Invalid supplemental notice path')
  })
})
