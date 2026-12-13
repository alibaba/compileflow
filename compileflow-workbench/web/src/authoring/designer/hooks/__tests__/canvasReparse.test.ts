import { type Cell, type Graph, Model } from '@antv/x6'
import { renderHook } from '@testing-library/react'
import { describe, it, expect, vi } from 'vitest'

import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { useCanvasSync } from '../useCanvasSync'

vi.mock('@antv/x6', async () => import('@antv/x6/es/index.js'))
const read = (target: string) =>
  parseTbbpmXml(
    '<bpm code="test"><start id="s"><transition to="' +
      target +
      '"/></start><end id="' +
      target +
      '"/></bpm>'
  ).data!

function renderModel(target: string, edgeId: string | null) {
  const model = new Model()
  const selected = new Set<Cell>()
  model.on('cell:removed', ({ cell }) => selected.delete(cell))
  const ref = {
    current: Object.assign(model, {
      getSelectedCells: () => [...selected],
      getCellById: (id: string) => model.getCell(id),
      select: (cell: Cell) => selected.add(cell),
      unselect: (cells: Cell[]) => cells.forEach((cell) => selected.delete(cell)),
      resetSelection: (cell: Cell) => {
        selected.clear()
        selected.add(cell)
      },
    }) as unknown as Graph,
  }
  const syncing = { current: false }
  const { rerender } = renderHook(
    ({ flow, connectionScope, selectedEdgeId }) =>
      useCanvasSync(ref, syncing, {
        nodes: flow.nodes,
        connections: flow.connections,
        selectedNodeId: null,
        selectedEdgeId,
        connectionScope,
        viewportVisible: false,
        nodeToX6Cell: (n) => ({ id: n.id, shape: 'rect' }),
        connectionToX6Edge: (c) => ({
          id: c.id,
          shape: 'edge',
          source: { cell: c.sourceId },
          target: { cell: c.targetId },
        }),
        checkNodeChanged: () => true,
        syncNodeToCell: () => {},
        checkEdgeChanged: () => true,
        syncEdgeToCell: (e, c) => {
          e.setSource({ cell: c.sourceId })
          e.setTarget({ cell: c.targetId })
        },
      }),
    { initialProps: { flow: read(target), connectionScope: 'initial', selectedEdgeId: edgeId } }
  )
  return { model, selected, rerender }
}

describe('canonical graph reconciliation across XML parses', () => {
  it('restores both nodes and edges when a generated edge ID becomes a node ID and back', () => {
    const { model, selected, rerender } = renderModel('end', 'transition_0')
    expect(selected.size).toBe(1)
    for (const target of ['transition_0', 'end']) {
      const flow = read(target)
      rerender({ flow, connectionScope: target, selectedEdgeId: null })
      expect(model.getNodes().map((node) => node.id)).toEqual(['s', target])
      expect(model.getEdges().map((e) => [e.id, e.getSourceCellId(), e.getTargetCellId()])).toEqual(
        [[flow.connections[0].id, 's', target]]
      )
      expect(selected.size).toBe(0)
      selected.add(model.getCell(target))
    }
  })

  it('removes tools and the selection when a reused ID can no longer prove ownership', () => {
    const { model, selected, rerender } = renderModel('end', 'transition_0')
    const edge = model.getEdges()[0]
    expect(edge.hasTools()).toBe(true)
    rerender({ flow: read('other'), connectionScope: 'reparsed', selectedEdgeId: null })
    expect(selected.size).toBe(0)
    expect(edge.hasTools()).toBe(false)
  })
})
