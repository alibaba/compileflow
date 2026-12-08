import { createHash } from 'node:crypto'
import { existsSync, readdirSync, readFileSync, realpathSync } from 'node:fs'
import path from 'node:path'
import { TextDecoder } from 'node:util'

import type { Plugin } from 'vite'

const NOTICE_NAME =
  /^(?:(?:licen[cs]e|copying)(?:[._-][a-z0-9-]+)?|(?:notice|third[-_ ]?party[-_ ]?notices?|copyright(?:notice)?|ofl)(?:\.(?:txt|md|markdown|rst))?)$/i
const LICENSE_NAME = /^(?:licen[cs]e|copying)(?:[._-][a-z0-9-]+)?$/i
const VITE_RUNTIME_MODULES = new Set([
  '\0commonjsHelpers.js',
  '\0vite/modulepreload-polyfill.js',
  '\0vite/preload-helper.js',
])

interface NoticeFile {
  file: string
  bytes: Buffer
  sha256: string
  source?: string
  excerpt?: SourceExcerpt
  asset?: SourceAsset
}

interface PackageUse {
  root: string
  name: string
  version: string
  roles: Set<string>
}

interface SourceAsset {
  name: string
  attribution: string
  license: string
  file: string
  source: string
  sha256: string
}

interface SourceExcerpt {
  start: number
  end: number
  sourceSha256: string
}

interface SupplementalSource {
  file: string
  originalFile: string
  source: string
  sha256: string
  excerpt?: SourceExcerpt
  asset?: SourceAsset
}

interface NoticeIndex {
  file: string
  sha256: string
  bytes: number
  offset: number
  source?: string
  excerpt?: SourceExcerpt
  asset?: SourceAsset & { modified: false }
}

function digest(bytes: Buffer): string {
  return createHash('sha256').update(bytes).digest('hex')
}

function relativeFile(root: string, file: string): string {
  return path.relative(root, file).split(path.sep).join('/')
}

function readNotice(root: string, file: string): NoticeFile {
  const bytes = readFileSync(file)
  const text = new TextDecoder('utf-8', { fatal: true }).decode(bytes)
  if (!text.trim()) throw new Error(`Empty third-party notice: ${file}`)
  return { file: relativeFile(root, file), bytes, sha256: digest(bytes) }
}

function noticeFiles(root: string): NoticeFile[] {
  const found: NoticeFile[] = []
  function visit(directory: string): void {
    for (const entry of readdirSync(directory, { withFileTypes: true })) {
      if (entry.name === 'node_modules') continue
      const file = path.join(directory, entry.name)
      if (entry.isDirectory()) visit(file)
      else if (entry.isFile() && NOTICE_NAME.test(entry.name)) found.push(readNotice(root, file))
    }
  }
  visit(root)
  return found.sort((left, right) => (left.file < right.file ? -1 : left.file > right.file ? 1 : 0))
}

function packageIdentity(root: string, role: string): PackageUse {
  const metadata: unknown = JSON.parse(readFileSync(path.join(root, 'package.json'), 'utf8'))
  if (!metadata || typeof metadata !== 'object') throw new Error(`Invalid package: ${root}`)
  const { name, version } = metadata as { name?: unknown; version?: unknown }
  if (
    typeof name !== 'string' ||
    typeof version !== 'string' ||
    !name.trim() ||
    !version.trim() ||
    /[\r\n]/.test(name + version)
  ) {
    throw new Error(`Missing package name/version: ${root}`)
  }
  return { root, name, version, roles: new Set([role]) }
}

function modulePackage(id: string, projectRoot: string): string | undefined {
  const clean = (id.charCodeAt(0) === 0 ? id.slice(1) : id).split(/[?#]/, 1)[0]
  if (!path.isAbsolute(clean)) throw new Error(`Unattributed bundled module: ${id}`)
  const normalized = clean.split(path.sep).join('/')
  const boundary = normalized.lastIndexOf('/node_modules/')
  if (boundary >= 0) {
    const base = normalized.slice(0, boundary + '/node_modules/'.length)
    const segments = normalized.slice(base.length).split('/')
    const name = segments[0].startsWith('@') ? segments.slice(0, 2).join('/') : segments[0]
    return realpathSync(base + name)
  }
  const relative = path.relative(projectRoot, clean)
  if (relative.startsWith('..') || path.isAbsolute(relative)) {
    throw new Error(`Bundled module outside project or package: ${id}`)
  }
  return undefined
}

function safeRelative(value: string): boolean {
  return value.length > 0 && !path.isAbsolute(value) && !value.split(/[\\/]/).includes('..')
}

function verifyAsset(
  asset: SourceAsset,
  packageRoot: string,
  bundledAssets: Set<string>,
  identity: string
): void {
  if (
    !asset.name.trim() ||
    !asset.attribution.trim() ||
    !safeRelative(asset.file) ||
    !asset.source.startsWith('https://') ||
    !asset.license.startsWith('https://') ||
    digest(readFileSync(path.join(packageRoot, asset.file))) !== asset.sha256 ||
    !bundledAssets.has(asset.sha256)
  )
    throw new Error(`Supplemental notice asset mismatch: ${identity}`)
}

function verifyExcerpt(
  excerpt: SourceExcerpt,
  original: Buffer,
  expected: Buffer,
  identity: string
): void {
  const { start, end, sourceSha256 } = excerpt
  if (
    !Number.isSafeInteger(start) ||
    !Number.isSafeInteger(end) ||
    start < 0 ||
    end <= start ||
    end > original.length ||
    digest(original) !== sourceSha256 ||
    !original.subarray(start, end).equals(expected)
  )
    throw new Error(`Supplemental notice excerpt mismatch: ${identity}`)
}

function supplementalNotices(
  directory: string,
  sources: Record<string, SupplementalSource[]>,
  identity: string,
  packageRoot: string,
  bundledAssets: Set<string>
): NoticeFile[] {
  return (sources[identity] ?? []).map((source) => {
    if (!safeRelative(source.file) || !safeRelative(source.originalFile)) {
      throw new Error(`Invalid supplemental notice path: ${identity}`)
    }
    const file = path.resolve(directory, source.file)
    if (!realpathSync(file).startsWith(realpathSync(directory) + path.sep)) {
      throw new Error(`Supplemental notice escapes its directory: ${identity}`)
    }
    const notice = readNotice(directory, file)
    if (notice.sha256 !== source.sha256 || !source.source.startsWith('https://')) {
      throw new Error(`Supplemental notice provenance mismatch: ${identity}`)
    }
    if (source.asset) verifyAsset(source.asset, packageRoot, bundledAssets, identity)
    if (source.excerpt) {
      verifyExcerpt(
        source.excerpt,
        readFileSync(path.join(packageRoot, source.originalFile)),
        notice.bytes,
        identity
      )
    }
    return {
      ...notice,
      file: source.originalFile,
      source: source.source,
      ...(source.excerpt ? { excerpt: source.excerpt } : {}),
      ...(source.asset ? { asset: source.asset } : {}),
    }
  })
}

function packageNotices(
  use: PackageUse,
  directory: string,
  sources: Record<string, SupplementalSource[]>,
  bundledAssets: Set<string>
): NoticeFile[] {
  const files = noticeFiles(use.root)
  const identity = `${use.name}@${use.version}`
  const rootLicense = files.some((file) => !file.file.includes('/') && LICENSE_NAME.test(file.file))
  const supplemental = supplementalNotices(directory, sources, identity, use.root, bundledAssets)
  if (!rootLicense && !supplemental.some((file) => !file.asset)) {
    throw new Error(`Missing own license text for bundled package ${identity}`)
  }
  return [...files, ...supplemental]
}

function readSupplementalSources(directory: string): Record<string, SupplementalSource[]> {
  const file = path.join(directory, 'sources.json')
  return (existsSync(file) ? JSON.parse(readFileSync(file, 'utf8')) : {}) as Record<
    string,
    SupplementalSource[]
  >
}

function verifySupplementalUsage(
  sources: Record<string, SupplementalSource[]>,
  identities: ReadonlyMap<string, unknown>,
  allowedUnused: readonly string[]
): void {
  const unused = Object.keys(sources).filter(
    (identity) => !identities.has(identity) && !allowedUnused.includes(identity)
  )
  if (unused.length) throw new Error(`Unused supplemental notices: ${unused.sort().join(', ')}`)
}

export function createThirdPartyNotices(
  projectDirectory: string,
  runtimePackageRoots: string[],
  allowedUnusedSupplementalNotices: readonly string[] = []
): { main: Plugin; worker: () => Plugin } {
  const projectRoot = realpathSync(projectDirectory)
  const packages = new Map<string, PackageUse>()
  const supplementalDirectory = path.join(projectRoot, 'licenses')
  const sources = readSupplementalSources(supplementalDirectory)

  function register(root: string, role: string): void {
    const existing = packages.get(root)
    if (existing) existing.roles.add(role)
    else packages.set(root, packageIdentity(root, role))
  }

  function collect(
    bundle: Record<string, { type: string; modules?: Record<string, unknown> }>,
    role: string
  ): void {
    for (const output of Object.values(bundle)) {
      if (output.type !== 'chunk') continue
      for (const id of Object.keys(output.modules ?? {})) {
        if (VITE_RUNTIME_MODULES.has(id)) {
          if (
            ![...packages.values()].some(
              (use) => use.name === 'vite' && use.roles.has('generated-runtime')
            )
          ) {
            throw new Error('Missing Vite runtime notice attribution')
          }
          continue
        }
        const root = modulePackage(id, projectRoot)
        if (root) register(root, role)
      }
    }
  }

  function render(bundledAssets: Set<string>): { text: Buffer; index: string } {
    const sections: Buffer[] = [Buffer.from('CompileFlow Workbench third-party notices\n')]
    let offset = sections[0].length
    function append(bytes: Buffer): void {
      sections.push(bytes)
      offset += bytes.length
    }
    function appendFiles(files: NoticeFile[]): NoticeIndex[] {
      return files.map((file) => {
        append(Buffer.from(`\n--- ${file.file}${file.source ? ` (${file.source})` : ''} ---\n`))
        if (file.asset) {
          append(
            Buffer.from(
              `Unmodified asset: ${file.asset.name} — ${file.asset.file}\nAttribution: ${file.asset.attribution}\nLicense: ${file.asset.license}\nSource: ${file.asset.source}\nSHA-256: ${file.asset.sha256}\n`
            )
          )
        }
        const start = offset
        append(file.bytes)
        append(Buffer.from('\n'))
        return {
          file: file.file,
          sha256: file.sha256,
          bytes: file.bytes.length,
          offset: start,
          ...(file.source ? { source: file.source } : {}),
          ...(file.excerpt ? { excerpt: file.excerpt } : {}),
          ...(file.asset ? { asset: { ...file.asset, modified: false as const } } : {}),
        }
      })
    }

    const identities = new Map<string, { use: PackageUse; files: NoticeFile[] }>()
    const errors: string[] = []
    for (const use of packages.values()) {
      try {
        const files = packageNotices(use, supplementalDirectory, sources, bundledAssets)
        const identity = `${use.name}@${use.version}`
        const previous = identities.get(identity)
        if (previous) {
          const signature = (items: NoticeFile[]) =>
            JSON.stringify(
              items.map((file) => [file.file, file.sha256, file.source, file.excerpt, file.asset])
            )
          if (signature(previous.files) !== signature(files)) {
            throw new Error(`Conflicting notice texts for ${identity}`)
          }
          for (const role of use.roles) previous.use.roles.add(role)
        } else identities.set(identity, { use, files })
      } catch (error) {
        errors.push(error instanceof Error ? error.message : String(error))
      }
    }
    if (errors.length) throw new Error(errors.sort().join('\n'))
    verifySupplementalUsage(sources, identities, allowedUnusedSupplementalNotices)
    const entries = [...identities.entries()].sort(([left], [right]) =>
      left < right ? -1 : left > right ? 1 : 0
    )
    const inventory = entries.map(([identity, { use, files }]) => {
      append(Buffer.from(`\n=== ${identity} ===\n`))
      return {
        name: use.name,
        version: use.version,
        roles: [...use.roles].sort(),
        files: appendFiles(files),
      }
    })
    const publicDirectory = path.join(projectRoot, 'public')
    const assetFiles = existsSync(publicDirectory) ? noticeFiles(publicDirectory) : []
    if (
      existsSync(path.join(publicDirectory, 'fonts/sora-latin.woff2')) &&
      !assetFiles.some((file) => file.file === 'fonts/OFL.txt')
    ) {
      throw new Error('Missing Sora font license text')
    }
    append(Buffer.from('\n=== Static asset notices ===\n'))
    const assets = appendFiles(assetFiles)
    const text = Buffer.concat(sections)
    return {
      text,
      index: `${JSON.stringify({ notices: 'THIRD_PARTY_NOTICES.txt', sha256: digest(text), packages: inventory, assets }, null, 2)}\n`,
    }
  }

  return {
    main: {
      name: 'workbench-third-party-notices',
      apply: 'build',
      buildStart() {
        packages.clear()
        for (const root of runtimePackageRoots) register(realpathSync(root), 'generated-runtime')
      },
      generateBundle(_options, bundle) {
        collect(bundle, 'main')
        const bundledAssets = new Set(
          Object.values(bundle)
            .filter((output) => output.type === 'asset')
            .map((output) => digest(Buffer.from(output.source)))
        )
        const notice = render(bundledAssets)
        this.emitFile({ type: 'asset', fileName: 'THIRD_PARTY_NOTICES.txt', source: notice.text })
        this.emitFile({ type: 'asset', fileName: 'THIRD_PARTY_NOTICES.json', source: notice.index })
      },
    },
    worker: () => ({
      name: 'workbench-worker-third-party-notices',
      apply: 'build',
      generateBundle(_options, bundle) {
        collect(bundle, 'worker')
      },
    }),
  }
}
