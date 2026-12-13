import { describe, expect, it } from 'vitest'

import { isNodeAncestor, nodeAncestors, type HierarchicalNode } from '../nodeHierarchy'
import { findEnclosingTbbpmLoop, type TbbpmNode, type TbbpmNodeType } from '../tbbpm'

function node(id: string, type: TbbpmNodeType, parentId?: string): TbbpmNode {
  return { id, type, parentId, position: { x: 0, y: 0 }, properties: {} }
}

function index<T extends HierarchicalNode>(nodes: T[]): ReadonlyMap<string, T> {
  return new Map(nodes.map((entry) => [entry.id, entry]))
}

describe('node hierarchy', () => {
  it('walks lexical ancestors nearest first without including the node itself', () => {
    const root = node('outer', 'foreach')
    const inner = node('inner', 'while', root.id)
    const scope = node('scope', 'subBpm', inner.id)
    const control = node('break', 'break', scope.id)
    const nodes = index([control, root, scope, inner])

    expect([...nodeAncestors(control, nodes)]).toEqual([scope, inner, root])
    expect(findEnclosingTbbpmLoop(control, nodes)).toBe(inner)
    expect(findEnclosingTbbpmLoop(inner, nodes)).toBe(root)
    expect(findEnclosingTbbpmLoop(root, nodes)).toBeUndefined()
  })

  it('finds no enclosing iteration in an ordinary nested subprocess', () => {
    const scope = node('scope', 'subBpm')
    const task = node('task', 'autoTask', scope.id)
    expect(findEnclosingTbbpmLoop(task, index([scope, task]))).toBeUndefined()
  })

  it('stops on missing ancestors and returns the known prefix', () => {
    const scope = node('scope', 'subBpm', 'missing')
    const control = node('control', 'continue', scope.id)
    const nodes = index([scope, control])
    expect([...nodeAncestors(control, nodes)]).toEqual([scope])
    expect(findEnclosingTbbpmLoop(control, nodes)).toBeUndefined()
  })

  it('excludes self-parenting from lexical ancestry while rejecting cyclic reparenting', () => {
    const loop = node('loop', 'foreach', 'loop')
    const nodes = index([loop])
    expect([...nodeAncestors(loop, nodes)]).toEqual([])
    expect(findEnclosingTbbpmLoop(loop, nodes)).toBeUndefined()
    expect(isNodeAncestor('unrelated', loop, nodes)).toBe(true)
  })

  it('stops a multi-node cycle without yielding any node twice', () => {
    const a = node('a', 'subBpm', 'b')
    const b = node('b', 'subBpm', 'c')
    const c = node('c', 'subBpm', 'b')
    const nodes = index([a, b, c])
    expect([...nodeAncestors(a, nodes)]).toEqual([b, c])
    expect(findEnclosingTbbpmLoop(a, nodes)).toBeUndefined()
    expect(isNodeAncestor('unrelated', a, nodes)).toBe(true)
  })
})
