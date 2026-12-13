import type { Graph } from '@antv/x6'
import { describe, expect, it, vi } from 'vitest'

import type { ProcessNode } from '@/shared/processes/types/flowDefinition'

import { buildScopeIndex, fitScopeNodes, scopeForNode, scopePath } from '../scopeNavigation'

const node = (id: string, type: ProcessNode['type'], parentId?: string) =>
  ({ id, type, parentId, name: id, position: { x: 0, y: 0 }, properties: {} }) as ProcessNode

describe('scope navigation projection', () => {
  it('uses canonical immediate containment and follows nested selection without changing data', () => {
    const nodes = [
      node('root', 'start'),
      node('outer', 'foreach'),
      node('inner', 'subBpm', 'outer'),
      node('task', 'scriptTask', 'inner'),
      node('sibling', 'timerTask', 'outer'),
    ]
    const before = structuredClone(nodes)
    const index = buildScopeIndex(nodes)
    expect(index.children.get(null)?.map((x) => x.id)).toEqual(['root', 'outer'])
    expect(index.children.get('outer')?.map((x) => x.id)).toEqual(['inner', 'sibling'])
    expect(scopeForNode(index, 'task')).toBe('inner')
    expect(scopeForNode(index, 'inner')).toBe('inner')
    expect(scopeForNode(index, 'inner', false)).toBe('outer')
    expect(scopePath(index, 'inner').map((x) => x.id)).toEqual(['outer', 'inner'])
    expect(nodes).toEqual(before)
  })
  it('supports BPMN subprocesses but does not treat an external call as a local scope', () => {
    const index = buildScopeIndex([
      node('outer', 'bpmn:SubProcess'),
      node('call', 'bpmn:CallActivity', 'outer'),
      node('task', 'bpmn:ScriptTask', 'outer'),
    ])
    expect(index.containers.map((x) => x.id)).toEqual(['outer'])
    expect(scopeForNode(index, 'call')).toBe('outer')
    expect(scopeForNode(index, 'task')).toBe('outer')
  })
  it('makes malformed orphan or cycle nodes reachable at the root without following invalid ancestry', () => {
    const index = buildScopeIndex([
      node('orphan', 'scriptTask', 'missing'),
      node('a', 'while', 'b'),
      node('b', 'foreach', 'a'),
      node('child', 'scriptTask', 'a'),
    ])
    expect(scopePath(index, 'a')).toEqual([])
    expect(scopeForNode(index, 'child')).toBeNull()
    expect(index.children.get(null)?.map((x) => x.id)).toEqual(['orphan', 'a', 'b', 'child'])
  })
  it('fits only the requested nodes and never deletes, hides or edits any graph cell', () => {
    const first = { id: 'first', isNode: () => true },
      second = { id: 'second', isNode: () => true }
    const area = { x: 10, y: 20, width: 100, height: 80, getCenter: () => ({ x: 60, y: 60 }) }
    const graph = {
      container: { clientWidth: 800, clientHeight: 600 },
      getPlugin: () => undefined,
      getCellById: (id: string) => (id === 'first' ? first : id === 'second' ? second : undefined),
      getCellsBBox: vi.fn(() => area),
      resize: vi.fn(),
      zoomToRect: vi.fn(),
      centerPoint: vi.fn(),
      removeCell: vi.fn(),
      addNode: vi.fn(),
    } as unknown as Graph
    expect(fitScopeNodes(graph, ['first', 'missing'])).toBe(true)
    expect(graph.getCellsBBox).toHaveBeenCalledWith([first])
    expect(graph.centerPoint).toHaveBeenCalledWith(60, 60)
    expect(graph.removeCell).not.toHaveBeenCalled()
    expect(graph.addNode).not.toHaveBeenCalled()
    expect(fitScopeNodes(graph, [])).toBe(false)
  })
})
