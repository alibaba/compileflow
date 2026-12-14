import { fileURLToPath, URL } from 'node:url'
import { stdout } from 'node:process'

import { JSDOM } from 'jsdom'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'

// Render only the two featured definitions. The public page needs neither the
// Workbench runtime nor a second implementation of the workflow XML codecs.
const root = fileURLToPath(new URL('.', import.meta.url))
const server = await createServer({
  root,
  configFile: false,
  logLevel: 'error',
  resolve: { alias: { '@': root + 'src' } },
  esbuild: { jsx: 'automatic' },
  server: { middlewareMode: true, watch: null, hmr: false },
  optimizeDeps: { noDiscovery: true },
})
const dom = new JSDOM()
try {
  // This script runs in a separate build process.
  for (const key of ['DOMParser', 'Node', 'Element', 'XMLSerializer', 'document']) {
    globalThis[key] = dom.window[key]
  }
  const load = (path) => server.ssrLoadModule('/src/' + path)
  const preview = (name) => load('shared/processes/presentation/' + name)
  const { SHOWCASES } = await load('home/showcases.ts')
  const { EngineArt, FlowSignature } = await load('home/EngineArt.tsx')
  const { findBuiltInExample } = await load('shared/api/builtInExamples.ts')
  const { readFlowDefinition, projectFlowPreview } = await preview('FlowPreview.tsx')
  const { layoutScene } = await preview('sceneLayout.ts')
  const { FlowScene } = await preview('FlowScene.tsx')
  const { default: css } = await preview('FlowScene.module.css?inline')
  const render = (component, props, identifierPrefix) =>
    renderToStaticMarkup(createElement(component, props), { identifierPrefix })
  const models = []
  for (const [model, { id }] of Object.entries(SHOWCASES)) {
    const example = findBuiltInExample(id)
    if (example?.modelType !== model) throw new Error('Missing showcase ' + id)
    const definition = await readFlowDefinition(example.code, model)
    const graph = definition && projectFlowPreview(definition)
    const scene = graph && layoutScene(graph)
    if (!scene) throw new Error('Unsupported showcase graph ' + id)
    const svg = render(
      FlowScene,
      { graph, scene, label: model, onSelect() {}, playing: false },
      model
    )
    const connections = graph.edges.map(({ id, sourceId, targetId }) => [id, sourceId, targetId])
    models.push({ model, id, svg, xml: example.code, connections })
  }
  const art = Object.fromEntries(
    ['process', 'deploy', 'durable'].map((kind) => [kind, render(EngineArt, { kind }, kind)])
  )
  const signature = render(FlowSignature, { className: 'signature' }, 'signature')
  stdout.write(JSON.stringify({ css, models, art, signature }))
} finally {
  dom.window.close()
  await server.close()
}
