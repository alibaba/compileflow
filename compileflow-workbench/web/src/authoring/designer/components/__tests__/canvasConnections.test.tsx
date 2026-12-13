import type { Edge, Graph, Node } from '@antv/x6'
import { act, render } from '@testing-library/react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'

import { createMultiSelectionTools } from '../../canvas/selectionTools'
import { useCanvasSync } from '../../hooks/useCanvasSync'
import { useX6Graph } from '../../hooks/useX6Graph'
import { addNode, loadOperateProcess, moveNodes, updateNode } from '../../store/editorSlice'
import BpmnCanvas from '../BpmnCanvas'
import TbbpmCanvas from '../TbbpmCanvas'

const graph = vi.hoisted(() => ({
  on: vi.fn(),
  off: vi.fn(),
  getPlugin: vi.fn(),
  select: vi.fn(),
  getSelectedCells: vi.fn(),
  getCellById: vi.fn(),
}))
vi.mock('@/app/hooks', () => ({
  useAppDispatch: () => store.dispatch,
  useAppSelector: (selector: (state: ReturnType<typeof store.getState>) => unknown) =>
    selector(store.getState()),
}))
vi.mock('../../context', () => ({ useDesignerContext: () => ({ graphRef: { current: null } }) }))
vi.mock('../../hooks/useCanvasSync', () => ({ useCanvasSync: vi.fn() }))
vi.mock('../../hooks/useX6Graph', () => ({
  useX6Graph: vi.fn((_container: unknown, options: { onReady: (value: unknown) => void }) => {
    options.onReady(graph)
    return { current: graph }
  }),
}))
vi.mock('../nodes/registerBpmnNodes', () => ({ registerBpmnNodes: vi.fn() }))
vi.mock('../nodes/registerTbbpmNodes', () => ({
  registerTbbpmNodes: vi.fn(),
  getTbbpmNodeConfig: () => ({ width: 100, height: 80 }),
}))

const original = {
  id: 'edge',
  sourceId: 'a',
  targetId: 'b',
  sourcePort: 'right',
  targetPort: 'left',
  name: 'Branch',
  condition: 'ok',
  waypoints: [{ x: 10, y: 20 }],
}

describe.each(['BPMN', 'TBBPM'] as const)('%s canvas connection round-trip', (type) => {
  beforeEach(() => {
    vi.clearAllMocks()
    graph.getSelectedCells.mockReturnValue([])
    graph.getCellById.mockReturnValue(undefined)
    store.dispatch(loadOperateProcess.pending('document', 'flow'))
    store.dispatch(
      loadOperateProcess.fulfilled(
        {
          flow:
            type === 'TBBPM'
              ? {
                  type,
                  id: 'flow',
                  code: 'flow',
                  name: 'Flow',
                  nodes: [
                    { id: 'start', type: 'start', position: { x: 0, y: 0 }, properties: {} },
                    {
                      id: 'task',
                      type: 'autoTask',
                      position: { x: 100, y: 0 },
                      properties: {},
                    },
                    { id: 'end', type: 'end', position: { x: 200, y: 0 }, properties: {} },
                    { id: 'break', type: 'break', position: { x: 300, y: 0 }, properties: {} },
                    {
                      id: 'continue',
                      type: 'continue',
                      position: { x: 400, y: 0 },
                      properties: {},
                    },
                  ],
                  connections: [original],
                }
              : {
                  type,
                  id: 'flow',
                  code: 'flow',
                  name: 'Flow',
                  nodes: [],
                  connections: [original],
                },
          warnings: [],
          operateProcessCode: 'flow',
          revision: '00000000-0000-4000-8000-000000000001',
        },
        'document',
        'flow'
      )
    )
  })

  const mount = () =>
    render(<Provider store={store}>{type === 'BPMN' ? <BpmnCanvas /> : <TbbpmCanvas />}</Provider>)

  it('restores persisted TBBPM node sizes on creation and history synchronization', () => {
    if (type !== 'TBBPM') return
    mount()
    const calls = vi.mocked(useCanvasSync).mock.calls
    const options = calls[calls.length - 1][2]
    const node = {
      id: 'task',
      type: 'autoTask' as const,
      name: 'Task',
      position: { x: 10, y: 20 },
      size: { width: 220, height: 140 },
      properties: {},
    }
    expect(options.nodeToX6Cell(node)).toMatchObject(node.size)
    const cell = {
      position: vi.fn(() => node.position),
      getSize: () => ({ width: 100, height: 80 }),
      getData: () => ({ label: 'Task' }),
      replaceData: vi.fn(),
      resize: vi.fn(),
    }
    expect(options.checkNodeChanged(cell as unknown as Node, node)).toBe(true)
    options.syncNodeToCell(cell as unknown as Node, node)
    expect(cell.resize).toHaveBeenCalledWith(220, 140)
  })

  it('reconnects an existing edge once without losing its condition or name', () => {
    mount()
    const handler = graph.on.mock.calls.find(([name]) => name === 'edge:connected')?.[1]
    act(() => {
      handler({
        edge: {
          id: 'edge',
          getSourceCellId: () => 'a',
          getTargetCellId: () => 'c',
          getSourcePortId: () => 'right',
          getTargetPortId: () => 'left',
          getVertices: () => [{ x: 30, y: 40 }],
        },
      })
    })
    expect(store.getState().editor.present.currentProcess?.connections).toEqual([
      { ...original, targetId: 'c', waypoints: [{ x: 30, y: 40 }] },
    ])
  })

  const addSelectedParentAndChild = () => {
    store.dispatch(
      addNode(
        type === 'BPMN'
          ? {
              id: 'parent',
              type: 'bpmn:SubProcess',
              position: { x: 0, y: 100 },
              properties: {},
            }
          : { id: 'parent', type: 'while', position: { x: 0, y: 100 }, properties: {} }
      )
    )
    store.dispatch(
      addNode(
        type === 'BPMN'
          ? {
              id: 'child',
              type: 'bpmn:ServiceTask',
              parentId: 'parent',
              position: { x: 50, y: 150 },
              properties: {},
            }
          : {
              id: 'child',
              type: 'autoTask',
              parentId: 'parent',
              position: { x: 50, y: 150 },
              properties: {},
            }
      )
    )
    const parentKey = type === 'BPMN' ? '__parentId' : '__compileflowParentId'
    const nodes = [
      { id: 'parent', x: 0, y: 100, width: 100 },
      { id: 'child', x: 50, y: 150, width: 40 },
    ].map(({ id, x, y, width }) => {
      let position = { x, y }
      return {
        id,
        isNode: () => true,
        isEdge: () => false,
        getData: () => (id === 'child' ? { [parentKey]: 'parent' } : {}),
        size: () => ({ width, height: 40 }),
        getBBox: () => ({ ...position, width, height: 40 }),
        position: (nextX?: number, nextY?: number) => {
          if (nextX !== undefined && nextY !== undefined) position = { x: nextX, y: nextY }
          return position
        },
      }
    })
    graph.getSelectedCells.mockReturnValue(nodes)
    graph.getCellById.mockImplementation((id: string) => nodes.find((node) => node.id === id))
    store.dispatch(UndoActionCreators.clearHistory())
    return nodes
  }

  it('persists programmatic alignment of a selected child as well as its parent', () => {
    addSelectedParentAndChild()
    mount()

    act(() =>
      createMultiSelectionTools(graph as unknown as Graph, (positions) =>
        store.dispatch(moveNodes(positions))
      ).align.alignLeft()
    )

    const modelNodes = store.getState().editor.present.currentProcess?.nodes ?? []
    expect(modelNodes.find((node) => node.id === 'parent')?.position.x).toBe(0)
    expect(modelNodes.find((node) => node.id === 'child')?.position.x).toBe(0)
    expect(store.getState().editor.past).toHaveLength(1)
  })

  it('persists a selected parent and child drag as one undoable model change', () => {
    const nodes = addSelectedParentAndChild()
    mount()
    for (const node of nodes) {
      const { x, y } = node.position()
      node.position(x + 100, y + 100)
    }
    const moved = graph.on.mock.calls.find(([name]) => name === 'node:moved')?.[1]
    expect(moved).toBeTypeOf('function')

    act(() => {
      moved({ node: nodes[1] })
    })

    const positions = () =>
      store
        .getState()
        .editor.present.currentProcess?.nodes.filter(
          (node) => node.id === 'parent' || node.id === 'child'
        )
        .map(({ id, position }) => ({ id, position }))
    const movedPositions = [
      { id: 'parent', position: { x: 100, y: 200 } },
      { id: 'child', position: { x: 150, y: 250 } },
    ]
    expect(positions()).toEqual(movedPositions)
    expect(store.getState().editor.past).toHaveLength(1)
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(positions()).toEqual([
      { id: 'parent', position: { x: 0, y: 100 } },
      { id: 'child', position: { x: 50, y: 150 } },
    ])
    act(() => {
      store.dispatch(UndoActionCreators.redo())
    })
    expect(positions()).toEqual(movedPositions)
  })

  it('persists a mixed node and independent edge drag as one history entry', () => {
    for (const [id, x, y] of [
      ['a', 0, 0],
      ['b', 200, 0],
      ['c', 100, 140],
    ] as const) {
      store.dispatch(
        addNode(
          type === 'BPMN'
            ? { id, type: 'bpmn:ServiceTask', position: { x, y }, properties: {} }
            : { id, type: 'autoTask', position: { x, y }, properties: {} }
        )
      )
    }
    store.dispatch(UndoActionCreators.clearHistory())
    const finalPosition = { x: 160, y: 180 }
    const finalVertices = [{ x: 70, y: 60 }]
    const node = {
      id: 'c',
      isNode: () => true,
      isEdge: () => false,
      position: () => finalPosition,
    } as unknown as Node
    const edge = {
      id: original.id,
      isNode: () => false,
      isEdge: () => true,
      getVertices: () => finalVertices,
    } as unknown as Edge
    graph.getSelectedCells.mockReturnValue([node, edge])
    graph.getCellById.mockImplementation((id: string) =>
      id === node.id ? node : id === edge.id ? edge : undefined
    )
    mount()
    const verticesChanged = graph.on.mock.calls.find(
      ([name]) => name === 'edge:change:vertices'
    )?.[1]
    const moved = graph.on.mock.calls.find(([name]) => name === 'node:moved')?.[1]

    act(() => {
      verticesChanged({ edge, options: { selection: true } })
    })
    expect(store.getState().editor.past).toHaveLength(0)
    expect(store.getState().editor.present.currentProcess?.connections).toEqual([original])
    act(() => {
      moved({ node })
      moved({ node })
    })

    const current = store.getState().editor.present.currentProcess!
    expect(current.nodes.find((item) => item.id === 'c')?.position).toEqual(finalPosition)
    expect(current.nodes.find((item) => item.id === 'a')?.position).toEqual({ x: 0, y: 0 })
    expect(current.nodes.find((item) => item.id === 'b')?.position).toEqual({ x: 200, y: 0 })
    expect(current.connections).toEqual([{ ...original, waypoints: finalVertices }])
    expect(store.getState().editor.past).toHaveLength(1)
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(
      store.getState().editor.present.currentProcess?.nodes.find((item) => item.id === 'c')
        ?.position
    ).toEqual({ x: 100, y: 140 })
    expect(store.getState().editor.present.currentProcess?.connections).toEqual([original])
    act(() => {
      store.dispatch(UndoActionCreators.redo())
    })
    expect(store.getState().editor.present.currentProcess?.connections).toEqual([
      { ...original, waypoints: finalVertices },
    ])
    expect(
      store.getState().editor.present.currentProcess?.nodes.find((item) => item.id === 'c')
        ?.position
    ).toEqual(finalPosition)
  })

  it('creates edges with their persisted waypoints', () => {
    mount()
    const calls = vi.mocked(useCanvasSync).mock.calls
    const options = calls[calls.length - 1][2]
    expect(options.connectionToX6Edge(original)).toMatchObject({
      vertices: original.waypoints,
      zIndex: -1,
      source: { cell: 'a', port: 'right' },
      target: { cell: 'b', port: 'left' },
    })
  })

  it('detects a side-only change on the same connected nodes', () => {
    mount()
    const calls = vi.mocked(useCanvasSync).mock.calls
    const options = calls[calls.length - 1][2]
    const edge = {
      getData: () => ({ condition: original.condition }),
      getLabels: () => [{ attrs: { label: { text: original.name } } }],
      getSourceCellId: () => original.sourceId,
      getTargetCellId: () => original.targetId,
      getSourcePortId: () => 'bottom',
      getTargetPortId: () => original.targetPort,
      getVertices: () => original.waypoints,
    }
    expect(options.checkEdgeChanged(edge as unknown as Edge, original)).toBe(true)
    expect(
      options.checkEdgeChanged(edge as unknown as Edge, { ...original, sourcePort: 'bottom' })
    ).toBe(false)
  })

  it('enforces terminal and entry-only TBBPM port directions', () => {
    if (type !== 'TBBPM') return
    mount()
    const calls = vi.mocked(useX6Graph).mock.calls
    const validateConnection = calls[calls.length - 1][1]?.validateConnection
    expect(validateConnection).toBeTypeOf('function')
    expect(
      validateConnection?.({
        sourceView: { cell: { id: 'task', shape: 'tbbpm-auto-task' } },
        targetView: { cell: { id: 'start', shape: 'tbbpm-start' } },
      })
    ).toBe(false)
    for (const [id, shape] of [
      ['end', 'tbbpm-end'],
      ['break', 'tbbpm-break'],
      ['continue', 'tbbpm-continue'],
    ]) {
      expect(
        validateConnection?.({
          sourceView: { cell: { id, shape } },
          targetView: { cell: { id: 'task', shape: 'tbbpm-auto-task' } },
        })
      ).toBe(false)
    }
    expect(
      validateConnection?.({
        sourceView: { cell: { id: 'start', shape: 'tbbpm-start' } },
        targetView: { cell: { id: 'task', shape: 'tbbpm-auto-task' } },
      })
    ).toBe(true)
  })

  it('restores endpoints and clears vertices when undo changes only geometry', () => {
    mount()
    const calls = vi.mocked(useCanvasSync).mock.calls
    const options = calls[calls.length - 1][2]
    const edge = {
      getData: () => ({ condition: original.condition }),
      getLabels: () => [{ attrs: { label: { text: original.name } } }],
      getSourceCellId: () => 'a',
      getTargetCellId: () => 'c',
      getSourcePortId: () => 'right',
      getTargetPortId: () => 'left',
      getVertices: () => original.waypoints,
      replaceData: vi.fn(),
      setLabels: vi.fn(),
      setVertices: vi.fn(),
      setSource: vi.fn(),
      setTarget: vi.fn(),
    }
    const restored = { ...original, waypoints: undefined }
    expect(options.checkEdgeChanged(edge as unknown as Edge, restored)).toBe(true)
    options.syncEdgeToCell(edge as unknown as Edge, restored)
    expect(edge.setTarget).toHaveBeenCalledWith({ cell: 'b', port: 'left' })
    expect(edge.setVertices).toHaveBeenCalledWith([])
  })
  if (type === 'TBBPM') {
    it.each(['break', 'continue'] as const)(
      'allows a conditional %s to connect its normal fallback inside the same loop',
      (exitType) => {
        store.dispatch(
          addNode({
            id: 'loop',
            type: 'while',
            position: { x: 0, y: 200 },
            properties: { condition: 'false', maxIterations: 1 },
          })
        )
        store.dispatch(
          updateNode({
            documentRequestId: store.getState().editor.present.documentRequestId,
            id: exitType,
            updates: { parentId: 'loop', properties: { condition: 'false' } },
          })
        )
        store.dispatch(
          updateNode({
            documentRequestId: store.getState().editor.present.documentRequestId,
            id: 'task',
            updates: { parentId: 'loop' },
          })
        )
        mount()
        const calls = vi.mocked(useX6Graph).mock.calls
        const validateConnection = calls[calls.length - 1][1]?.validateConnection
        expect(validateConnection).toBeTypeOf('function')
        expect(
          validateConnection?.({
            sourceView: { cell: { id: exitType, shape: `tbbpm-${exitType}` } },
            targetView: { cell: { id: 'task', shape: 'tbbpm-auto-task' } },
          })
        ).toBe(true)
      }
    )
  }
})
