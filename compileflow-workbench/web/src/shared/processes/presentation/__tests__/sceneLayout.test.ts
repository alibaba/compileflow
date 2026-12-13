import { describe, expect, it } from 'vitest'

import { findBuiltInExample } from '@/shared/api/builtInExamples'
import { DEFAULT_TBBPM_WITH_NODES_XML } from '@/shared/processes/tbbpmTemplates'

import { projectFlowPreview, readFlowDefinition } from '../FlowPreview'
import { layoutScene } from '../sceneLayout'

async function readExample(id: string) {
  const example = findBuiltInExample(id)!
  return projectFlowPreview((await readFlowDefinition(example.code!, example.modelType))!)!
}

describe('featured flow diagrams', () => {
  it('projects actual node and edge identities even if the catalog changes declaration order', async () => {
    const graph = await readExample('learn.tbbpm.parallel')
    const scene = layoutScene({ ...graph, nodes: [...graph.nodes].reverse() })!
    expect(scene.nodes.map(({ node }) => node.id)).toEqual([
      'start',
      'fork',
      'left',
      'right',
      'join',
      'end',
    ])
    expect(scene.paths.map(({ edge }) => edge)).toEqual(graph.edges)
    const branches = scene.paths.filter(({ edge }) => edge.sourceId === 'fork')
    expect(branches[0].delay).toBe(branches[1].delay)
    expect(branches[0].path).not.toBe(branches[1].path)
  })

  it('keeps both conditions distinct when two paths share the same target', async () => {
    const scene = layoutScene(await readExample('learn.bpmn.branch-selection'))!
    const branches = scene.paths.filter(({ edge }) => edge.sourceId === 'decision')
    expect(branches.map(({ label }) => label)).toEqual(['amount >= 100', 'amount < 100'])
    expect(branches[0].path).not.toBe(branches[1].path)
    expect(branches[0].delay).not.toBe(branches[1].delay)
  })

  it('defers to the general diagram for changed or unsupported connections', async () => {
    const graph = await readExample('learn.tbbpm.parallel')
    const retargeted = graph.edges.map((edge) =>
      edge.targetId === 'right' ? { ...edge, targetId: 'left' } : edge
    )
    expect(layoutScene({ ...graph, edges: retargeted })).toBeNull()
    expect(layoutScene({ ...graph, edges: graph.edges.slice(1) })).toBeNull()
    expect(layoutScene({ nodes: [], edges: [], viewBox: '0 0 0 0' })).toBeNull()
  })

  it('recognizes the exact Learn template and preserves its script identity', async () => {
    const template = (await readFlowDefinition(DEFAULT_TBBPM_WITH_NODES_XML, 'TBBPM'))!
    const scene = layoutScene(projectFlowPreview(template)!)!
    expect(scene.nodes.map(({ node }) => node.id)).toEqual(['start', 'buildGreeting', 'end'])
    expect(scene.paths).toHaveLength(2)
  })
})
