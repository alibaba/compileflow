import type { Graph } from '@antv/x6'
import { act, renderHook } from '@testing-library/react'
import type { PropsWithChildren } from 'react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import { loadOperateProcess, updateNode } from '@/authoring/designer/store/editorSlice'
import { selectNode } from '@/authoring/designer/store/uiSlice'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { BpmnNode, UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { clearDesignerClipboard } from '../clipboardStorage'
import { useClipboard } from '../useClipboard'

vi.mock('antd', () => ({
  App: { useApp: () => ({ message: { warning: vi.fn(), success: vi.fn(), error: vi.fn() } }) },
}))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

const flow: UnifiedProcessDefinition = {
  id: 'order',
  code: 'order',
  name: 'Order',
  type: 'TBBPM',
  nodes: [
    { id: 'loop', type: 'while', position: { x: 0, y: 0 }, properties: {} },
    { id: 'first', type: 'start', parentId: 'loop', position: { x: 10, y: 10 }, properties: {} },
    { id: 'task', type: 'autoTask', parentId: 'loop', position: { x: 20, y: 20 }, properties: {} },
    { id: 'last', type: 'end', parentId: 'loop', position: { x: 30, y: 30 }, properties: {} },
  ],
  connections: [
    { id: 'a', sourceId: 'first', targetId: 'task' },
    { id: 'b', sourceId: 'task', targetId: 'last', waypoints: [{ x: 25, y: 26 }] },
  ],
}

function load(document: UnifiedProcessDefinition) {
  store.dispatch(loadOperateProcess.pending(document.id, document.code))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: document,
        operateProcessCode: document.code,
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      document.id,
      document.code
    )
  )
  store.dispatch(UndoActionCreators.clearHistory())
}

const wrapper = ({ children }: PropsWithChildren) => <Provider store={store}>{children}</Provider>

describe('designer graph clipboard', () => {
  beforeEach(() => {
    clearDesignerClipboard()
    load(flow)
  })

  it('copies container descendants and internal edges as one undoable graph', () => {
    const { result } = renderHook(useClipboard, { wrapper })
    act(() => {
      result.current.copyNodes(['loop'])
      result.current.pasteNodes()
    })
    const pasted = store.getState().editor.present.currentProcess!
    expect(pasted.nodes).toHaveLength(8)
    expect(pasted.connections).toHaveLength(4)
    const copies = pasted.nodes.slice(4)
    const container = copies.find((node) => node.type === 'while')!
    expect(container.name).toBeUndefined()
    expect(copies.filter((node) => node.parentId === container.id)).toHaveLength(3)
    const copyIds = new Set(copies.map((node) => node.id))
    expect(
      pasted.connections
        .slice(2)
        .every((edge) => copyIds.has(edge.sourceId) && copyIds.has(edge.targetId))
    ).toBe(true)
    expect(pasted.connections[3].waypoints).toEqual([{ x: 75, y: 76 }])
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(store.getState().editor.present.currentProcess).toEqual(flow)
  })

  it('detaches a copied child from a container that was not copied', () => {
    const { result } = renderHook(useClipboard, { wrapper })
    act(() => {
      result.current.copyNodes(['task'])
      result.current.pasteNodes()
    })
    const nodes = store.getState().editor.present.currentProcess!.nodes
    expect(nodes[nodes.length - 1].parentId).toBeUndefined()
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'pastes a portable %s selection into an explicit destination without changing the source',
    (type) => {
      const tbbpmSource: UnifiedProcessDefinition = {
        id: 'source',
        code: 'source',
        name: 'Source',
        type: 'TBBPM',
        nodes: [
          { id: 'sourceScope', type: 'subBpm', position: { x: 10, y: 10 }, properties: {} },
          {
            id: 'first',
            type: 'autoTask',
            parentId: 'sourceScope',
            position: { x: 5000, y: 6000 },
            properties: {},
          },
          {
            id: 'second',
            type: 'autoTask',
            parentId: 'sourceScope',
            position: { x: 5300, y: 6100 },
            properties: {},
          },
        ],
        connections: [
          { id: 'route', sourceId: 'first', targetId: 'second', waypoints: [{ x: 5250, y: 6050 }] },
        ],
      }
      const tbbpmDestination: UnifiedProcessDefinition = {
        id: 'destination',
        code: 'destination',
        name: 'Destination',
        type: 'TBBPM',
        nodes: [{ id: 'target', type: 'subBpm', position: { x: 100, y: 100 }, properties: {} }],
        connections: [],
      }
      const toModel = (definition: typeof tbbpmSource): UnifiedProcessDefinition =>
        type === 'TBBPM'
          ? definition
          : {
              ...definition,
              type: 'BPMN',
              nodes: definition.nodes.map((node): BpmnNode => ({
                ...node,
                type: node.type === 'subBpm' ? 'bpmn:SubProcess' : 'bpmn:ServiceTask',
                properties: {},
              })),
            }
      const source = toModel(tbbpmSource)
      const destination = toModel(tbbpmDestination)
      load(source)
      const { result } = renderHook(useClipboard, { wrapper })
      act(() => result.current.copyNodes(['first', 'second']))
      act(() => load(destination))
      act(() => result.current.pasteIntoScope('target'))
      const pasted = store.getState().editor.present.currentProcess!
      const [first, second] = pasted.nodes.slice(1)
      expect(pasted.nodes[0]).toEqual(destination.nodes[0])
      expect(first.parentId).toBe('target')
      expect(second.parentId).toBe('target')
      expect(second.position.x - first.position.x).toBe(300)
      expect(second.position.y - first.position.y).toBe(100)
      expect(first.position.x).toBeLessThan(1000)
      expect(pasted.connections).toHaveLength(1)
      expect(pasted.connections[0]).toMatchObject({
        sourceId: first.id,
        targetId: second.id,
        waypoints: [{ x: first.position.x + 250, y: first.position.y + 50 }],
      })
      expect(store.getState().ui.selectedNodeId).toBe(first.id)
      expect(store.getState().editor.past).toHaveLength(1)
      act(() => {
        store.dispatch(UndoActionCreators.undo())
      })
      expect(store.getState().editor.present.currentProcess).toEqual(destination)
      act(() => {
        store.dispatch(UndoActionCreators.redo())
      })
      expect(store.getState().editor.present.currentProcess).toEqual(pasted)
    }
  )

  it('does not fall back to the root when the explicit destination is missing or not a scope', () => {
    const { result } = renderHook(useClipboard, { wrapper })
    act(() => {
      result.current.copyNodes(['task'])
      result.current.pasteIntoScope('deleted-scope')
      result.current.pasteIntoScope('task')
    })
    expect(store.getState().editor.present.currentProcess).toEqual(flow)
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('requires an enclosing loop for detached loop controls', () => {
    const document: UnifiedProcessDefinition = {
      ...flow,
      nodes: [
        ...flow.nodes,
        { id: 'stop', type: 'break', parentId: 'loop', position: { x: 80, y: 80 }, properties: {} },
        {
          id: 'body',
          type: 'subBpm',
          parentId: 'loop',
          position: { x: 100, y: 100 },
          properties: {},
        },
        { id: 'other', type: 'subBpm', position: { x: 400, y: 100 }, properties: {} },
      ],
    }
    load(document)
    const { result } = renderHook(useClipboard, { wrapper })
    act(() => {
      result.current.copyNodes(['stop'])
      result.current.pasteNodes()
      result.current.pasteIntoScope('other')
    })
    expect(store.getState().editor.present.currentProcess).toEqual(document)
    expect(store.getState().editor.past).toHaveLength(0)
    act(() => result.current.pasteIntoScope('body'))
    expect(store.getState().editor.present.currentProcess!.nodes.slice(-1)[0]).toMatchObject({
      type: 'break',
      parentId: 'body',
    })
    expect(store.getState().editor.past).toHaveLength(1)
  })

  it('reanchors an offscreen portable graph at the visible destination without changing relative geometry', () => {
    const canvas = {
      container: { getBoundingClientRect: () => ({ left: 0, top: 0, width: 800, height: 600 }) },
      getPlugin: () => undefined,
      getGraphArea: () => ({ x: 4000, y: 5000, width: 800, height: 600 }),
      clientToLocal: ({ x, y }: { x: number; y: number }) => ({ x: x + 4000, y: y + 5000 }),
      zoom: () => 1,
    } as unknown as Graph
    const { result } = renderHook(() => useClipboard(canvas), { wrapper })
    act(() => {
      result.current.copyNodes(['loop'])
      result.current.pasteNodes()
    })
    const pasted = store.getState().editor.present.currentProcess!
    const [container, start, task, end] = pasted.nodes.slice(4)
    expect(container.position).toEqual({ x: 4290, y: 5240 })
    expect(start.position).toEqual({ x: 4300, y: 5250 })
    expect(task.position).toEqual({ x: 4310, y: 5260 })
    expect(end.position).toEqual({ x: 4320, y: 5270 })
    expect(pasted.connections.slice(-1)[0]?.waypoints).toEqual([{ x: 4315, y: 5266 }])
    expect(store.getState().editor.past).toHaveLength(1)
  })

  it('copies the latest canonical property edit even before React has rendered it', () => {
    const { result } = renderHook(useClipboard, { wrapper })
    act(() => {
      store.dispatch(
        updateNode({
          id: 'task',
          documentRequestId: store.getState().editor.present.documentRequestId,
          updates: { name: 'Latest task' },
        })
      )
      result.current.copyNodes(['task'])
      result.current.pasteNodes()
    })
    expect(store.getState().editor.present.currentProcess!.nodes.slice(-1)[0]?.name).toBe(
      'Latest taskdesigner.clipboard.pasteSuffix'
    )
  })

  it('duplicates the canonical node properties instead of stale canvas data', () => {
    const configured: UnifiedProcessDefinition = {
      ...flow,
      nodes: flow.nodes.map((node) =>
        node.id === 'task'
          ? {
              ...node,
              properties: {
                action: {
                  actionType: 'class',
                  className: 'com.example.OrderService',
                  method: 'execute',
                },
              },
            }
          : node
      ),
    }
    load(configured)
    const { result } = renderHook(useClipboard, { wrapper })

    act(() => result.current.duplicateNodes(['task']))

    const nodes = store.getState().editor.present.currentProcess!.nodes
    expect(nodes).toHaveLength(5)
    expect(nodes[4]).toMatchObject({
      parentId: 'loop',
      position: { x: 70, y: 70 },
      properties: configured.nodes[2].properties,
    })
    expect(store.getState().ui.selectedNodeId).toBe(nodes[4].id)
    expect(store.getState().editor.past).toHaveLength(1)
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'duplicates a nested %s selection without crossing scope or connection boundaries',
    (modelType) => {
      const structure = [
        { id: 'outer', type: 'subBpm' },
        { id: 'left', type: 'subBpm', parentId: 'outer' },
        { id: 'group', type: 'subBpm', parentId: 'left' },
        { id: 'start', type: 'start', parentId: 'group' },
        { id: 'first', type: 'autoTask', parentId: 'group' },
        { id: 'second', type: 'autoTask', parentId: 'group' },
        { id: 'end', type: 'end', parentId: 'group' },
        { id: 'outside', type: 'autoTask', parentId: 'left' },
        { id: 'right', type: 'subBpm', parentId: 'outer' },
        { id: 'peer', type: 'autoTask', parentId: 'right' },
        { id: 'unselected', type: 'autoTask', parentId: 'right' },
      ] as const
      const tbbpm: UnifiedProcessDefinition = {
        ...flow,
        nodes: structure.map((node, index) => ({
          ...node,
          name: node.id,
          position: { x: index * 100, y: 100 },
          properties: {},
        })),
        connections: [
          { id: 'inside-start', sourceId: 'start', targetId: 'first' },
          { id: 'inside-task', sourceId: 'first', targetId: 'second' },
          { id: 'inside-end', sourceId: 'second', targetId: 'end' },
          { id: 'outside-group', sourceId: 'group', targetId: 'outside' },
          { id: 'outside-peer', sourceId: 'peer', targetId: 'unselected' },
        ],
      }
      const document: UnifiedProcessDefinition =
        modelType === 'TBBPM'
          ? tbbpm
          : {
              ...tbbpm,
              type: 'BPMN',
              nodes: tbbpm.nodes.map((node): BpmnNode => ({
                ...node,
                type:
                  node.type === 'subBpm'
                    ? 'bpmn:SubProcess'
                    : node.type === 'start'
                      ? 'bpmn:StartEvent'
                      : node.type === 'end'
                        ? 'bpmn:EndEvent'
                        : 'bpmn:ServiceTask',
                properties: {},
              })),
            }
      load(document)
      const { result } = renderHook(useClipboard, { wrapper })

      // The child is also selected; it must still be included only once.
      // The peer belongs to a different scope and must retain that scope.
      act(() => result.current.duplicateNodes(['group', 'first', 'peer']))

      const duplicated = store.getState().editor.present.currentProcess!
      const copies = duplicated.nodes.slice(document.nodes.length)
      expect(copies).toHaveLength(6)
      expect(duplicated.nodes.slice(0, document.nodes.length)).toEqual(document.nodes)
      expect(duplicated.connections.slice(0, document.connections.length)).toEqual(
        document.connections
      )
      const copyOf = (id: string) => copies.find((node) => node.name?.startsWith(id))!
      const group = copyOf('group')
      expect(group.parentId).toBe('left')
      expect(copyOf('peer').parentId).toBe('right')
      for (const id of ['start', 'first', 'second', 'end']) {
        expect(copyOf(id).parentId).toBe(group.id)
      }
      const copyIds = new Set(copies.map((node) => node.id))
      expect(copyIds.size).toBe(6)
      expect(document.nodes.every((node) => !copyIds.has(node.id))).toBe(true)
      const connections = duplicated.connections.slice(document.connections.length)
      expect(connections).toHaveLength(3)
      expect(connections.map((edge) => [edge.sourceId, edge.targetId])).toEqual([
        [copyOf('start').id, copyOf('first').id],
        [copyOf('first').id, copyOf('second').id],
        [copyOf('second').id, copyOf('end').id],
      ])
      expect(store.getState().ui.selectedNodeId).toBe(group.id)
      expect(store.getState().editor.past).toHaveLength(1)

      act(() => {
        store.dispatch(UndoActionCreators.undo())
      })
      expect(store.getState().editor.present.currentProcess).toEqual(document)
      act(() => {
        store.dispatch(UndoActionCreators.redo())
      })
      expect(store.getState().editor.present.currentProcess).toEqual(duplicated)
    }
  )

  it('keeps duplicated loop controls within their enclosing loop', () => {
    const document: UnifiedProcessDefinition = {
      ...flow,
      nodes: [
        ...flow.nodes,
        {
          id: 'body',
          type: 'subBpm',
          parentId: 'loop',
          position: { x: 100, y: 100 },
          properties: {},
        },
        {
          id: 'stop',
          type: 'break',
          parentId: 'body',
          position: { x: 200, y: 100 },
          properties: {},
        },
        {
          id: 'skip',
          type: 'continue',
          parentId: 'loop',
          position: { x: 300, y: 100 },
          properties: {},
        },
      ],
    }
    load(document)
    const { result } = renderHook(useClipboard, { wrapper })

    act(() => result.current.duplicateNodes(['body', 'stop', 'skip']))

    const duplicated = store.getState().editor.present.currentProcess!
    const copies = duplicated.nodes.slice(document.nodes.length)
    expect(copies).toHaveLength(3)
    const body = copies.find((node) => node.type === 'subBpm')!
    expect(body.parentId).toBe('loop')
    expect(copies.find((node) => node.type === 'break')?.parentId).toBe(body.id)
    expect(copies.find((node) => node.type === 'continue')?.parentId).toBe('loop')
    expect(duplicated.nodes.slice(0, document.nodes.length)).toEqual(document.nodes)
    expect(store.getState().ui.selectedNodeId).toBe(body.id)
    expect(store.getState().editor.past).toHaveLength(1)
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(store.getState().editor.present.currentProcess).toEqual(document)
  })

  it('rejects a clipboard from a different model without modifying the destination', () => {
    const { result } = renderHook(useClipboard, { wrapper })
    act(() => result.current.copyNodes(['task']))
    const bpmn: UnifiedProcessDefinition = {
      ...flow,
      id: 'bpmn',
      type: 'BPMN',
      nodes: [],
      connections: [],
    }
    act(() => load(bpmn))
    act(() => result.current.pasteNodes())
    expect(store.getState().editor.present.currentProcess).toEqual(bpmn)
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('remaps BPMN default flow and message references without changing the originals', () => {
    const bpmn: UnifiedProcessDefinition = {
      ...flow,
      type: 'BPMN',
      nodes: [
        {
          id: 'gateway',
          type: 'bpmn:ExclusiveGateway',
          position: { x: 0, y: 0 },
          properties: { default: 'edge' },
        },
        {
          id: 'wait',
          type: 'bpmn:ReceiveTask',
          position: { x: 100, y: 0 },
          properties: { messageRef: 'message' },
        },
      ],
      connections: [{ id: 'edge', sourceId: 'gateway', targetId: 'wait' }],
      messages: [{ id: 'message', name: 'Payment' }],
    }
    load(bpmn)
    const { result } = renderHook(useClipboard, { wrapper })
    act(() => {
      result.current.copyNodes(['gateway', 'wait'])
      result.current.pasteNodes()
    })
    const pasted = store.getState().editor.present.currentProcess!
    expect(pasted.nodes.slice(0, 2)).toEqual(bpmn.nodes)
    expect(pasted.nodes[2].properties).toMatchObject({ default: pasted.connections[1].id })
    expect(pasted.nodes[3].properties).toMatchObject({ messageRef: pasted.messages![1].id })
    for (const copy of [...pasted.nodes.slice(2), pasted.connections[1], pasted.messages![1]]) {
      expect(copy.id).toMatch(/^node_[\w-]+$/)
    }
    expect(pasted.messages).toHaveLength(2)
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(store.getState().editor.present.currentProcess).toEqual(bpmn)
  })

  it.each(['paste', 'duplicate'] as const)(
    'preserves imported TBBPM transition geometry through %s and XML export',
    (operation) => {
      const parsed = parseTbbpmXml(`<bpm code="geometry" name="Geometry">
        <start id="start"><transition to="first"/></start>
        <scriptTask id="first">
          <action type="script" language="qlexpress"><code>1</code></action>
          <transition to="second" g=":-15,20"/>
        </scriptTask>
        <scriptTask id="second">
          <action type="script" language="qlexpress"><code>2</code></action>
          <transition to="end"/>
        </scriptTask>
        <end id="end"/>
      </bpm>`)
      expect(parsed.success, parsed.error?.message).toBe(true)
      load(parsed.data!)
      const { result } = renderHook(useClipboard, { wrapper })

      act(() => {
        if (operation === 'paste') {
          result.current.copyNodes(['first', 'second'])
          result.current.pasteNodes()
        } else result.current.duplicateNodes(['first', 'second'])
      })

      const current = store.getState().editor.present.currentProcess!
      const copiedConnection = current.connections[current.connections.length - 1]!
      expect(copiedConnection).toMatchObject({ g: ':-15,20' })
      expect(copiedConnection.sourceId).not.toBe('first')
      const reopened = parseTbbpmXml(generateProcessXml(current))
      expect(reopened.success, reopened.error?.message).toBe(true)
      expect(
        reopened.data?.connections.find((edge) => edge.sourceId === copiedConnection.sourceId)
      ).toMatchObject({ g: ':-15,20' })
    }
  )
})

const selectionFlow: UnifiedProcessDefinition = {
  ...flow,
  nodes: [
    ...flow.nodes,
    { id: 'other', type: 'subBpm', position: { x: 400, y: 0 }, properties: {} },
    {
      id: 'peer',
      type: 'autoTask',
      parentId: 'other',
      position: { x: 420, y: 20 },
      properties: {},
    },
  ],
}

function selectionCanvas() {
  const cells = new Map<string, { id: string; isNode: () => boolean }>()
  const getCellById = vi.fn((id: string) => {
    if (!store.getState().editor.present.currentProcess?.nodes.some((node) => node.id === id))
      return undefined
    if (!cells.has(id)) cells.set(id, { id, isNode: () => true })
    return cells.get(id)
  })
  const resetSelection = vi.fn<(nodes: Array<{ id: string }>) => void>()
  const canvas = {
    container: { getBoundingClientRect: () => ({ left: 0, top: 0, width: 800, height: 600 }) },
    getPlugin: () => undefined,
    getGraphArea: () => ({ x: 0, y: 0, width: 800, height: 600 }),
    clientToLocal: ({ x, y }: { x: number; y: number }) => ({ x, y }),
    zoom: () => 1,
    getCellById,
    resetSelection,
  } as unknown as Graph
  return { canvas, getCellById, resetSelection }
}

describe('inserted graph selection', () => {
  beforeEach(() => {
    clearDesignerClipboard()
    load(selectionFlow)
  })

  it.each(['paste', 'duplicate'] as const)(
    'selects every new sibling root after %s while retaining the first inspector',
    (operation) => {
      const { canvas, resetSelection } = selectionCanvas()
      const { result } = renderHook(() => useClipboard(canvas), { wrapper })
      act(() => {
        if (operation === 'paste') {
          result.current.copyNodes(['task', 'peer'])
          result.current.pasteNodes()
        } else result.current.duplicateNodes(['task', 'peer'])
      })
      const copies = store.getState().editor.present.currentProcess!.nodes.slice(6)
      expect(resetSelection).toHaveBeenCalledTimes(1)
      expect(resetSelection.mock.calls[0][0].map((node) => node.id)).toEqual(
        copies.map((node) => node.id)
      )
      expect(store.getState().ui.selectedNodeId).toBe(copies[0].id)
      expect(store.getState().editor.past).toHaveLength(1)
    }
  )

  it('selects copied containers and peer roots without selecting their descendants twice', () => {
    const { canvas, resetSelection } = selectionCanvas()
    const { result } = renderHook(() => useClipboard(canvas), { wrapper })
    act(() => result.current.duplicateNodes(['loop', 'task', 'peer']))
    const copies = store.getState().editor.present.currentProcess!.nodes.slice(6)
    expect(copies).toHaveLength(5)
    const container = copies.find((node) => node.type === 'while')!
    const peer = copies.find((node) => node.parentId === 'other')!
    expect(resetSelection.mock.calls[0][0].map((node) => node.id)).toEqual([container.id, peer.id])
    expect(copies.filter((node) => node.parentId === container.id)).toHaveLength(3)
    expect(store.getState().ui.selectedNodeId).toBe(container.id)
  })

  it('selects all roots pasted into an explicit destination scope', () => {
    const { canvas, resetSelection } = selectionCanvas()
    const { result } = renderHook(() => useClipboard(canvas), { wrapper })
    act(() => {
      result.current.copyNodes(['task', 'peer'])
      result.current.pasteIntoScope('other')
    })
    const copies = store.getState().editor.present.currentProcess!.nodes.slice(6)
    expect(copies.every((node) => node.parentId === 'other')).toBe(true)
    expect(resetSelection.mock.calls[0][0].map((node) => node.id)).toEqual(
      copies.map((node) => node.id)
    )
  })

  it('selects only the latest group when two paste commands precede the next render', () => {
    const { canvas, resetSelection } = selectionCanvas()
    const { result } = renderHook(() => useClipboard(canvas), { wrapper })
    act(() => {
      result.current.copyNodes(['task', 'peer'])
      result.current.pasteNodes()
      result.current.pasteNodes()
    })
    const copies = store.getState().editor.present.currentProcess!.nodes.slice(6)
    expect(copies).toHaveLength(4)
    expect(resetSelection).toHaveBeenCalledTimes(1)
    expect(resetSelection.mock.calls[0][0].map((node) => node.id)).toEqual(
      copies.slice(2).map((node) => node.id)
    )
    expect(store.getState().editor.past).toHaveLength(2)
  })

  it.each(['undo', 'document', 'selection'] as const)(
    'drops a pending group when %s supersedes the insertion',
    (change) => {
      const { canvas, resetSelection } = selectionCanvas()
      const { result } = renderHook(() => useClipboard(canvas), { wrapper })
      act(() => {
        result.current.duplicateNodes(['task', 'peer'])
        if (change === 'undo') store.dispatch(UndoActionCreators.undo())
        else if (change === 'document')
          load({ ...selectionFlow, id: 'destination', code: 'destination' })
        else store.dispatch(selectNode('loop'))
      })
      expect(resetSelection).not.toHaveBeenCalled()
      act(() => {
        if (change === 'undo') store.dispatch(UndoActionCreators.redo())
        else
          store.dispatch(
            updateNode({
              id: 'loop',
              documentRequestId: store.getState().editor.present.documentRequestId,
              updates: { name: 'Later edit' },
            })
          )
      })
      expect(resetSelection).not.toHaveBeenCalled()
    }
  )

  it('does not transfer a pending group to a replacement canvas', () => {
    const original = selectionCanvas()
    const replacement = selectionCanvas()
    const { result, rerender } = renderHook(({ canvas }) => useClipboard(canvas), {
      wrapper,
      initialProps: { canvas: original.canvas },
    })
    act(() => {
      result.current.duplicateNodes(['task', 'peer'])
      rerender({ canvas: replacement.canvas })
    })
    expect(original.resetSelection).not.toHaveBeenCalled()
    expect(replacement.resetSelection).not.toHaveBeenCalled()
  })

  it('does not partially select a group whose cells are no longer on the canvas', () => {
    const { canvas, getCellById, resetSelection } = selectionCanvas()
    getCellById.mockReturnValue(undefined)
    const { result } = renderHook(() => useClipboard(canvas), { wrapper })
    act(() => result.current.duplicateNodes(['task', 'peer']))
    expect(resetSelection).not.toHaveBeenCalled()
    act(() => {
      store.dispatch(
        updateNode({
          id: 'loop',
          documentRequestId: store.getState().editor.present.documentRequestId,
          updates: { name: 'Later edit' },
        })
      )
    })
    expect(resetSelection).not.toHaveBeenCalled()
  })
})
