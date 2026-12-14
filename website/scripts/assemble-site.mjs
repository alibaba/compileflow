import { cpSync, copyFileSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { join } from 'node:path'
const root = fileURLToPath(new URL('../../', import.meta.url))
const dist = join(root, 'website/dist')
const workbench = join(root, 'compileflow-workbench/web/dist')
if (!existsSync(join(dist, 'index.html')) || !existsSync(join(workbench, 'index.html'))) throw new Error('Build website and standalone Workbench first')
if (!readFileSync(join(workbench, 'index.html'), 'utf8').includes('/workbench/assets/')) throw new Error('Workbench was not built with the website asset base')
const dest = join(dist, 'workbench')
rmSync(dest, { recursive: true, force: true })
mkdirSync(dest, { recursive: true })
cpSync(workbench, dest, { recursive: true })
// Opt in only in the copy hosted beside the product site. The original static
// distribution and Workbench Server must remain independently deployable.
const entry = join(dest, 'index.html')
const html = readFileSync(entry, 'utf8')
if (!/<html\b/.test(html)) throw new Error('Missing Workbench document root')
writeFileSync(entry, html.replace(/<html\b/, '<html data-compileflow-site="true"'))
for (const name of ['LICENSE', 'NOTICE']) copyFileSync(join(root, name), join(dist, name))
console.log('Assembled website, documentation, Workbench and license notices')
