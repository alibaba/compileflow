import type { Graph, Node } from '@antv/x6'
import { describe, expect, it, vi } from 'vitest'

import { createMultiSelectionTools } from '../selectionTools'

function createNode(id: string, x: number, y: number, width: number, height: number) {
  return {
    id,
    isNode: () => true,
    position: () => ({ x, y }),
    size: () => ({ height, width }),
    getBBox: () => ({ x, y, width, height }),
  } as unknown as Node
}

function createGraph(nodes: Node[]) {
  return { getSelectedCells: () => nodes } as unknown as Graph
}

describe('selection layout', () => {
  it('distributes middle nodes horizontally and includes the fixed endpoint positions', () => {
    const nodes = [
      createNode('a', 0, 10, 50, 30),
      createNode('b', 70, 20, 50, 30),
      createNode('c', 200, 30, 50, 30),
    ]
    const applyLayout = vi.fn()

    createMultiSelectionTools(createGraph(nodes), applyLayout).distribute.distributeHorizontal()

    expect(applyLayout).toHaveBeenCalledExactlyOnceWith([
      { id: 'a', x: 0, y: 10 },
      { id: 'b', x: 100, y: 20 },
      { id: 'c', x: 200, y: 30 },
    ])
    expect(nodes[1].position()).toEqual({ x: 70, y: 20 })
  })

  it('distributes middle nodes vertically and includes the fixed endpoint positions', () => {
    const nodes = [
      createNode('a', 10, 0, 40, 50),
      createNode('b', 20, 70, 40, 50),
      createNode('c', 30, 200, 40, 50),
    ]
    const applyLayout = vi.fn()

    createMultiSelectionTools(createGraph(nodes), applyLayout).distribute.distributeVertical()

    expect(applyLayout).toHaveBeenCalledExactlyOnceWith([
      { id: 'a', x: 10, y: 0 },
      { id: 'b', x: 20, y: 100 },
      { id: 'c', x: 30, y: 200 },
    ])
    expect(nodes[1].position()).toEqual({ x: 20, y: 70 })
  })

  it.each([
    [
      'alignLeft',
      [
        { id: 'a', x: 10, y: 20 },
        { id: 'b', x: 10, y: 100 },
      ],
    ],
    [
      'alignRight',
      [
        { id: 'a', x: 70, y: 20 },
        { id: 'b', x: 110, y: 100 },
      ],
    ],
    [
      'alignTop',
      [
        { id: 'a', x: 10, y: 20 },
        { id: 'b', x: 110, y: 20 },
      ],
    ],
    [
      'alignBottom',
      [
        { id: 'a', x: 10, y: 140 },
        { id: 'b', x: 110, y: 100 },
      ],
    ],
    [
      'alignCenterVertical',
      [
        { id: 'a', x: 40, y: 20 },
        { id: 'b', x: 60, y: 100 },
      ],
    ],
    [
      'alignCenterHorizontal',
      [
        { id: 'a', x: 10, y: 80 },
        { id: 'b', x: 110, y: 60 },
      ],
    ],
  ] as const)('computes %s for nodes with different dimensions', (method, expected) => {
    const nodes = [createNode('a', 10, 20, 80, 40), createNode('b', 110, 100, 40, 80)]
    const applyLayout = vi.fn()

    createMultiSelectionTools(createGraph(nodes), applyLayout).align[method]()

    expect(applyLayout).toHaveBeenCalledExactlyOnceWith(expected)
  })
})
