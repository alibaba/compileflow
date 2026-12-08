import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs'
import { join, resolve, relative, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import { parse } from 'parse5'
const dist = fileURLToPath(new URL('../dist/', import.meta.url))
const origin = 'https://compileflow.github.io'
function list(p) {
  return readdirSync(p, { withFileTypes: true }).flatMap(e => {
    const target = join(p, e.name)
    if (e.isSymbolicLink()) throw new Error('Unexpected output symlink: ' + target)
    if (e.isDirectory()) return list(target)
    if (!e.isFile() || /\.(?:map|pem|key|env)$/i.test(e.name) || e.name.startsWith('.')) {
      throw new Error('Unexpected output file: ' + target)
    }
    return [target]
  })
}
const files = list(dist)
const documents = new Map()
function walk(node, fn) {
  fn(node)
  for (const child of node.childNodes ?? []) walk(child, fn)
  if (node.content) walk(node.content, fn)
}
for (const file of files.filter(p => p.endsWith('.html'))) {
  const parsed = parse(readFileSync(file, 'utf8'))
  const ids = new Set(), links = []
  walk(parsed, node => {
    for (const attr of node.attrs ?? []) {
      if (attr.name === 'id' || attr.name === 'name') ids.add(attr.value)
      if (['href', 'src', 'poster'].includes(attr.name)) links.push(attr.value)
    }
  })
  documents.set(file, { ids, links })
}
function fileFor(pathname) {
  const target = resolve(dist, '.' + decodeURIComponent(pathname))
  if (target !== resolve(dist) && !target.startsWith(resolve(dist) + sep)) throw new Error('Path escapes output')
  if (existsSync(target) && statSync(target).isDirectory()) return join(target, 'index.html')
  return target
}
const errors = []
for (const [file, doc] of documents) {
  const pathname = '/' + relative(dist, file).split(sep).join('/')
  const page = pathname.endsWith('/index.html') ? pathname.slice(0, -'index.html'.length) : pathname
  for (const value of doc.links) {
    if (/^(javascript:|vbscript:)/i.test(value.trim())) { errors.push(page + ': executable URL'); continue }
    if (!value || /^(data:|mailto:|tel:)/i.test(value)) continue
    let url
    try { url = new URL(value, origin + page) } catch { errors.push(page + ': malformed link ' + value); continue }
    if (url.origin !== origin) continue
    let target
    try { target = fileFor(url.pathname) } catch { errors.push(page + ': invalid path ' + value); continue }
    if (!existsSync(target)) { errors.push(page + ': missing ' + value); continue }
    if (url.hash && url.hash !== '#' && !url.hash.startsWith('#/') && documents.has(target)) {
      const fragment = decodeURIComponent(url.hash.slice(1))
      if (!documents.get(target).ids.has(fragment)) errors.push(page + ': missing anchor ' + value)
    }
  }
}
for (const required of ['index.html', 'zh/index.html', 'docs/index.html', 'zh/docs/index.html', 'workbench/index.html', 'release.json', 'LICENSE', 'NOTICE']) {
  if (!existsSync(join(dist, required))) errors.push('Missing required output: ' + required)
}
if (errors.length) throw new Error(errors.slice(0, 80).join('\n') + '\n' + errors.length + ' invalid links/assets')
console.log('Verified ' + documents.size + ' HTML documents and ' + files.length + ' static files')
