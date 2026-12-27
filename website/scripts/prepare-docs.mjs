import { createHash } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, realpathSync, writeFileSync, copyFileSync } from 'node:fs'
import { dirname, join, relative, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from '@playwright/test'
import { renderMermaid } from '@mermaid-js/mermaid-cli'
import puppeteer from 'puppeteer'
import GithubSlugger from 'github-slugger'
import { unified } from 'unified'
import remarkParse from 'remark-parse'
import remarkGfm from 'remark-gfm'
import remarkStringify from 'remark-stringify'
import { visit } from 'unist-util-visit'

const website = fileURLToPath(new URL('../', import.meta.url))
const root = resolve(website, '..')
const publicDir = join(website, 'public')
const generated = join(website, 'src/content/docs')
const generatedMetadata = join(website, 'src/generated')
const git = (...args) => execFileSync('git', args, { cwd: root, encoding: 'utf8' }).trim()
const commit = git('rev-parse', 'HEAD')
if (process.env.SOURCE_COMMIT && process.env.SOURCE_COMMIT !== commit) throw new Error('Selected source commit does not match checkout')
if (process.env.SOURCE_COMMIT && git('status', '--porcelain')) throw new Error('Publishing requires a clean source checkout')
const channel = process.env.SITE_CHANNEL || 'preview'
const version = readFileSync(join(root, 'pom.xml'), 'utf8').match(/<version>([^<]+)<\/version>/)?.[1]
if (!version || !/^\d+\.\d+\.\d+(?:-[A-Za-z0-9.-]+)?$/.test(version) || !['preview', 'stable'].includes(channel)) throw new Error('Invalid source version or channel')
if (channel === 'stable' && (version.endsWith('-SNAPSHOT') || git('status', '--porcelain'))) throw new Error('Stable publication requires a clean non-SNAPSHOT revision')
const release = { version, commit, channel, repository: 'alibaba/compileflow' }
const processor = unified().use(remarkParse).use(remarkGfm).use(remarkStringify, { fences: true, bullet: '-', listItemIndent: 'one' })
const posix = (p) => p.split(sep).join('/')
const mkdir = (p) => mkdirSync(p, { recursive: true })
const write = (p, content) => { mkdir(dirname(p)); writeFileSync(p, content) }
function allFiles(directory) {
  return readdirSync(directory, { withFileTypes: true }).flatMap(entry => {
    const p = join(directory, entry.name)
    return entry.isDirectory() ? allFiles(p) : entry.isFile() ? [p] : []
  })
}
function assertInsideRoot(p) {
  const rel = relative(realpathSync(root), realpathSync(p))
  if (rel === '..' || rel.startsWith('..' + sep)) throw new Error('Documentation path escapes repository: ' + p)
}
function repositoryUrl(p, suffix = '') {
  assertInsideRoot(p)
  const kind = statSync(p).isDirectory() ? 'tree' : 'blob'
  const path = posix(relative(root, p)).split('/').map(encodeURIComponent).join('/')
  return 'https://github.com/alibaba/compileflow/' + kind + '/' + commit + '/' + path + suffix
}
function textOf(node) {
  if (typeof node.value === 'string') return node.value
  if (node.type === 'image') return node.alt ?? ''
  return (node.children || []).map(textOf).join('')
}
const docs = new Map()
const routes = new Set()
for (const lang of ['en', 'zh']) {
  for (const source of allFiles(join(root, 'docs', lang)).filter(p => p.endsWith('.md')).sort()) {
    const rel = posix(relative(join(root, 'docs', lang), source))
    const slug = rel.replace(/(^|\/)README\.md$/, '$1index.md').replace(/\.md$/, '')
    const route = (lang === 'zh' ? '/zh' : '') + '/docs/' + slug.replace(/(^|\/)index$/, '$1')
    const canonical = route.endsWith('/') ? route : route + '/'
    if (routes.has(canonical)) throw new Error('Duplicate document route: ' + canonical)
    routes.add(canonical)
    const tree = processor.parse(readFileSync(source, 'utf8'))
    const heading = tree.children.find(node => node.type === 'heading' && node.depth === 1)
    if (!heading) throw new Error('Missing document title: ' + source)
    const slugger = new GithubSlugger()
    const topAnchor = slugger.slug(textOf(heading))
    docs.set(source, { source, lang, slug, route: canonical, tree, heading, topAnchor })
  }
}
for (const p of [generated, join(publicDir, '_docs-assets'), join(publicDir, '_diagrams'), join(publicDir, 'brand')]) {
  rmSync(p, { recursive: true, force: true }); mkdir(p)
}
write(join(generatedMetadata, 'release.json'), JSON.stringify(release, null, 2) + '\n')
write(join(publicDir, 'release.json'), JSON.stringify(release, null, 2) + '\n')
const workbench = join(root, 'compileflow-workbench/web')
copyFileSync(join(workbench, 'src/shell/mark.svg'), join(publicDir, 'brand/mark.svg'))
const showcase = execFileSync(process.execPath, [join(workbench, 'render-showcase.mjs')], { cwd: workbench })
write(join(generatedMetadata, 'showcase.json'), showcase)
function asset(p) {
  assertInsideRoot(p)
  const rel = posix(relative(root, p))
  const dest = join(publicDir, '_docs-assets', rel)
  mkdir(dirname(dest)); copyFileSync(p, dest)
  return '/_docs-assets/' + rel.split('/').map(encodeURIComponent).join('/')
}
function rewriteUrl(url, doc, isImage = false) {
  if (/^(?:javascript|vbscript|data):/i.test(url.trim())) throw new Error('Unsupported documentation URL scheme: ' + relative(root, doc.source))
  if (!url || url.startsWith('#') || url.startsWith('mailto:')) return url
  const internal = url.match(/^https:\/\/github\.com\/alibaba\/compileflow\/(?:blob|tree)\/(?:master|main)\/(.+)$/)
  let raw = url
  if (internal) raw = internal[1]
  else if (/^[a-z][a-z0-9+.-]*:/i.test(url) || url.startsWith('//')) return url
  const index = raw.search(/[?#]/)
  const pathname = index === -1 ? raw : raw.slice(0, index)
  const suffix = index === -1 ? '' : raw.slice(index)
  if (!pathname) return url
  const target = resolve(internal ? root : dirname(doc.source), decodeURIComponent(pathname))
  if (!existsSync(target)) throw new Error('Broken source link in ' + relative(root, doc.source) + ': ' + url)
  assertInsideRoot(target)
  let candidate = target
  if (existsSync(candidate) && statSync(candidate).isDirectory() && existsSync(join(candidate, 'README.md'))) candidate = join(candidate, 'README.md')
  if (!existsSync(candidate)) throw new Error('Broken source link in ' + relative(root, doc.source) + ': ' + url)
  assertInsideRoot(candidate)
  const mapped = docs.get(candidate)
  if (mapped) {
    const anchor = suffix.startsWith('#') && decodeURIComponent(suffix.slice(1)) === mapped.topAnchor ? '#_top' : suffix
    return mapped.route + anchor
  }
  if (isImage || /^docs\/specs\/.+\.(?:json|ya?ml|xsd)$/i.test(posix(relative(root, candidate)))) {
    if (!statSync(candidate).isFile()) throw new Error('Expected an asset file: ' + candidate)
    return asset(candidate) + suffix
  }
  return repositoryUrl(candidate, suffix)
}
const diagrams = new Map()
for (const doc of docs.values()) {
  const imageDefinitions = new Set()
  visit(doc.tree, 'imageReference', node => imageDefinitions.add(node.identifier))
  visit(doc.tree, ['link', 'image', 'definition'], node => {
    node.url = rewriteUrl(node.url, doc, node.type === 'image' || imageDefinitions.has(node.identifier))
  })
  visit(doc.tree, 'code', (node, index, parent) => {
    if (node.lang !== 'mermaid' || typeof index !== 'number' || !parent) return
    const id = createHash('sha256').update(node.value).digest('hex').slice(0, 20)
    diagrams.set(id, node.value)
    parent.children[index] = { type: 'paragraph', children: [{ type: 'image', url: '/_diagrams/' + id + '.svg', alt: doc.lang === 'zh' ? '流程或架构图' : 'Process or architecture diagram' }] }
  })
  doc.tree.children = doc.tree.children.filter(node => node !== doc.heading)
  const target = join(generated, doc.lang === 'zh' ? 'zh/docs' : 'docs', doc.slug + '.md')
  const title = textOf(doc.heading)
  const firstParagraph = doc.tree.children.find(node => node.type === 'paragraph')
  const description = (firstParagraph ? textOf(firstParagraph) : title).replace(/\s+/g, ' ').trim().slice(0, 160) || title
  const banner = doc.lang === 'zh'
    ? (channel === 'preview' ? '开发预览 · ' : '正式版本 · ') + version
    : (channel === 'preview' ? 'Development preview · ' : 'Release · ') + version
  const front = '---\ntitle: ' + JSON.stringify(title) + '\ndescription: ' + JSON.stringify(description)
    + '\nbanner:\n  content: ' + JSON.stringify(banner)
    + '\neditUrl: ' + JSON.stringify('https://github.com/alibaba/compileflow/blob/' + commit + '/' + posix(relative(root, doc.source))) + '\n---\n\n'
  write(target, front + processor.stringify(doc.tree))
}
if (diagrams.size) {
  const executablePath = chromium.executablePath()
  if (!existsSync(executablePath)) throw new Error('Install Chromium with pnpm exec playwright install chromium')
  // Render sequentially in isolated pages of a single browser. Starting a new Chromium
  // for every diagram made documentation builds depend on repeated cold launches.
  const browser = await puppeteer.launch({
    executablePath,
    timeout: 120_000,
    args: ['--no-sandbox', '--disable-dev-shm-usage'],
  })
  try {
    for (const [id, source] of diagrams) {
      const { data } = await renderMermaid(browser, source, 'svg', {
        mermaidConfig: { securityLevel: 'strict', theme: 'neutral', flowchart: { htmlLabels: false } },
        backgroundColor: 'transparent',
        viewport: { width: 0, height: 0, deviceScaleFactor: 1 },
      })
      const svg = new TextDecoder().decode(data)
      if (!/<svg\b/i.test(svg) || /<script\b|\bon(?:load|error|click)\s*=|javascript:/i.test(svg)) {
        throw new Error('Invalid or executable SVG content: ' + id)
      }
      write(join(publicDir, '_diagrams', id + '.svg'), svg)
    }
  } finally {
    await browser.close()
  }
}
console.log('Prepared ' + docs.size + ' documents and ' + diagrams.size + ' diagrams for ' + version + ' (' + channel + ')')
