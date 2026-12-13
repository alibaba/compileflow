import { beforeEach, describe, expect, it } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import {
  addGraph,
  addNode,
  loadOperateProcess,
  moveNodes,
  replaceImportedProcess,
  saveProcess,
  updateProcessInfo,
} from '../editorSlice'

describe('editor history persistence metadata', () => {
  beforeEach(() => {
    store.dispatch(loadOperateProcess.pending('document', 'draft'))
    store.dispatch(
      loadOperateProcess.fulfilled(
        {
          flow: {
            id: 'draft',
            code: 'draft',
            name: 'Original',
            type: 'TBBPM',
            nodes: [],
            connections: [],
          },
          operateProcessCode: 'draft',
          revision: '00000000-0000-4000-8000-000000000001',
          warnings: [],
        },
        'document',
        'draft'
      )
    )
    store.dispatch(UndoActionCreators.clearHistory())
  })

  it('undo and redo preserve the latest CAS revision and compare against saved content', () => {
    store.dispatch(updateProcessInfo({ name: 'Saved' }))
    const savedChangeToken = store.getState().editor.present.changeToken
    store.dispatch(saveProcess.pending('save', undefined))
    store.dispatch(
      saveProcess.fulfilled(
        {
          localRevision: null,
          id: 'draft',
          updatedAt: 1788739200000,
          operateRevision: '00000000-0000-4000-8000-000000000002',
          savedChangeToken,
          documentRequestId: 'document',
        },
        'save',
        undefined
      )
    )
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present).toMatchObject({
      currentProcess: { name: 'Original', updatedAt: 1788739200000 },
      isModified: true,
      operateBinding: { revision: '00000000-0000-4000-8000-000000000002' },
    })
    store.dispatch(UndoActionCreators.redo())
    expect(store.getState().editor.present).toMatchObject({
      currentProcess: { name: 'Saved', updatedAt: 1788739200000 },
      isModified: false,
      operateBinding: { revision: '00000000-0000-4000-8000-000000000002' },
    })
  })

  it('undo does not cancel or forget an in-flight save', () => {
    store.dispatch(updateProcessInfo({ name: 'Pending' }))
    store.dispatch(saveProcess.pending('save', undefined))
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present).toMatchObject({
      currentProcess: { name: 'Original' },
      isSaving: true,
      activeSaveRequestId: 'save',
    })
  })

  it('undoes and redoes an imported document as one atomic edit', () => {
    store.dispatch(
      replaceImportedProcess({
        xml: '<bpm code="draft" name="Imported"><start id="imported-start"/></bpm>',
        type: 'TBBPM',
        documentRequestId: 'document',
      })
    )

    expect(store.getState().editor.present.currentProcess?.nodes).toMatchObject([
      { id: 'imported-start', type: 'start' },
    ])
    expect(store.getState().editor.past).toHaveLength(1)
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.currentProcess?.nodes).toEqual([])
    store.dispatch(UndoActionCreators.redo())
    expect(store.getState().editor.present.currentProcess?.nodes).toMatchObject([
      { id: 'imported-start', type: 'start' },
    ])
  })

  it('does not add malformed XML to history', () => {
    expect(() =>
      store.dispatch(
        replaceImportedProcess({
          xml: '<bpm><broken></bpm>',
          type: 'TBBPM',
          documentRequestId: 'document',
        })
      )
    ).toThrow()

    expect(store.getState().editor.past).toHaveLength(0)
    expect(store.getState().editor.present.currentProcess).toMatchObject({
      name: 'Original',
      nodes: [],
    })
  })

  it.each([
    { childFirst: false, childOffset: 0 },
    { childFirst: true, childOffset: 0 },
    { childFirst: false, childOffset: 5 },
    { childFirst: true, childOffset: 5 },
  ])(
    'applies one layout independently of parent order (childFirst=$childFirst, childOffset=$childOffset)',
    ({ childFirst, childOffset }) => {
      const original: TbbpmNode[] = [
        {
          id: 'root',
          type: 'while',
          position: { x: 10, y: 20 },
          properties: { condition: 'false' },
        },
        {
          id: 'child',
          type: 'while',
          parentId: 'root',
          position: { x: 30, y: 40 },
          properties: { condition: 'false' },
        },
        {
          id: 'leaf',
          type: 'autoTask',
          parentId: 'child',
          position: { x: 50, y: 60 },
          properties: {},
        },
        {
          id: 'sibling',
          type: 'autoTask',
          parentId: 'root',
          position: { x: 70, y: 80 },
          properties: {},
        },
      ]
      original.forEach((node) => store.dispatch(addNode(node)))
      store.dispatch(UndoActionCreators.clearHistory())
      store.dispatch(moveNodes(original.map((node) => ({ id: node.id, ...node.position }))))
      expect(store.getState().editor.past).toHaveLength(0)

      const positions = [
        { id: 'root', x: 110, y: 120 },
        { id: 'child', x: 30 + childOffset, y: 40 + childOffset },
      ]
      store.dispatch(moveNodes(childFirst ? positions.reverse() : positions))

      const expected = [
        { x: 110, y: 120 },
        { x: 30 + childOffset, y: 40 + childOffset },
        { x: 50 + childOffset, y: 60 + childOffset },
        { x: 170, y: 180 },
      ]
      expect(
        store.getState().editor.present.currentProcess?.nodes.map((node) => node.position)
      ).toEqual(expected)
      expect(store.getState().editor.past).toHaveLength(1)
      store.dispatch(UndoActionCreators.undo())
      expect(store.getState().editor.present.currentProcess?.nodes).toEqual(original)
      store.dispatch(UndoActionCreators.redo())
      expect(
        store.getState().editor.present.currentProcess?.nodes.map((node) => node.position)
      ).toEqual(expected)
    }
  )

  function addNestedGeometry() {
    const nodes: TbbpmNode[] = [
      { id: 'container', type: 'while', position: { x: 10, y: 20 }, properties: {} },
      {
        id: 'a',
        type: 'autoTask',
        parentId: 'container',
        position: { x: 40, y: 60 },
        properties: {},
      },
      {
        id: 'b',
        type: 'autoTask',
        parentId: 'container',
        position: { x: 180, y: 60 },
        properties: {},
      },
      { id: 'c', type: 'autoTask', position: { x: 420, y: 200 }, properties: {} },
    ]
    const connections = [
      { id: 'inner', sourceId: 'a', targetId: 'b', waypoints: [{ x: 100, y: 120 }] },
      { id: 'external', sourceId: 'container', targetId: 'c', waypoints: [{ x: 300, y: 160 }] },
    ]
    store.dispatch(addGraph({ nodes, connections, messages: [] }))
    store.dispatch(UndoActionCreators.clearHistory())
    return { nodes, connections }
  }

  it('commits a node and an unrelated selected edge together without changing unselected edges', () => {
    const original = addNestedGeometry()
    const positions = [{ id: 'c', x: 480, y: 240 }]
    const connections = [{ id: 'inner', waypoints: [{ x: 160, y: 160 }] }]
    store.dispatch(moveNodes(positions, connections))

    const first = store.getState().editor.present.currentProcess!
    expect(first.nodes.find((node) => node.id === 'c')?.position).toEqual({ x: 480, y: 240 })
    expect(first.nodes.filter((node) => node.id !== 'c')).toEqual(
      original.nodes.filter((node) => node.id !== 'c')
    )
    expect(first.connections).toEqual([
      { ...original.connections[0], waypoints: connections[0].waypoints },
      original.connections[1],
    ])
    expect(store.getState().editor.past).toHaveLength(1)

    const unchanged = store.getState().editor.present
    store.dispatch(moveNodes(positions, connections))
    expect(store.getState().editor.present).toBe(unchanged)
    expect(store.getState().editor.past).toHaveLength(1)
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.currentProcess?.nodes).toEqual(original.nodes)
    expect(store.getState().editor.present.currentProcess?.connections).toEqual(
      original.connections
    )
    store.dispatch(UndoActionCreators.redo())
    expect(store.getState().editor.present.currentProcess?.nodes).toEqual(first.nodes)
    expect(store.getState().editor.present.currentProcess?.connections).toEqual(first.connections)

    store.dispatch(
      moveNodes([{ id: 'c', x: 540, y: 280 }], [{ id: 'inner', waypoints: [{ x: 220, y: 200 }] }])
    )
    expect(store.getState().editor.past).toHaveLength(2)
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.currentProcess?.nodes).toEqual(first.nodes)
    expect(store.getState().editor.present.currentProcess?.connections).toEqual(first.connections)
  })

  it.each(['endpoints', 'container'] as const)(
    'does not translate explicit edge geometry twice when moving its %s',
    (selection) => {
      const original = addNestedGeometry()
      const positions =
        selection === 'container'
          ? [{ id: 'container', x: 70, y: 60 }]
          : [
              { id: 'a', x: 100, y: 100 },
              { id: 'b', x: 240, y: 100 },
            ]
      const connections = [{ id: 'inner', waypoints: [{ x: 160, y: 160 }] }]
      store.dispatch(moveNodes(positions, connections))

      const current = store.getState().editor.present.currentProcess!
      expect(current.nodes.find((node) => node.id === 'a')?.position).toEqual({ x: 100, y: 100 })
      expect(current.nodes.find((node) => node.id === 'b')?.position).toEqual({ x: 240, y: 100 })
      expect(current.nodes.find((node) => node.id === 'c')).toEqual(original.nodes[3])
      expect(current.connections).toEqual([
        { ...original.connections[0], waypoints: connections[0].waypoints },
        original.connections[1],
      ])
      expect(store.getState().editor.past).toHaveLength(1)
      store.dispatch(moveNodes(positions, connections))
      expect(store.getState().editor.past).toHaveLength(1)
      store.dispatch(UndoActionCreators.undo())
      expect(store.getState().editor.present.currentProcess?.nodes).toEqual(original.nodes)
      expect(store.getState().editor.present.currentProcess?.connections).toEqual(
        original.connections
      )
    }
  )

  it('can clear explicit geometry even when the final node positions did not change', () => {
    const original = addNestedGeometry()
    const positions = [{ id: 'c', ...original.nodes[3].position }]
    store.dispatch(moveNodes(positions, [{ id: 'inner', waypoints: [] }]))
    expect(store.getState().editor.present.currentProcess?.nodes).toEqual(original.nodes)
    expect(store.getState().editor.present.currentProcess?.connections[0].waypoints).toBeUndefined()
    expect(store.getState().editor.past).toHaveLength(1)
    store.dispatch(moveNodes(positions, [{ id: 'inner', waypoints: undefined }]))
    expect(store.getState().editor.past).toHaveLength(1)
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.currentProcess?.connections).toEqual(
      original.connections
    )
  })

  it('ignores geometry for a connection that no longer exists', () => {
    addNestedGeometry()
    const original = store.getState().editor.present
    store.dispatch(moveNodes([], [{ id: 'missing', waypoints: [{ x: 100, y: 200 }] }]))
    expect(store.getState().editor.present).toBe(original)
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('keeps separate node drags undoable while grouping one multi-node layout action', () => {
    const node = (id: string, x: number): TbbpmNode => ({
      id,
      type: 'note',
      name: id,
      position: { x, y: 0 },
      properties: { comment: '' },
    })
    store.dispatch(addNode(node('a', 0)))
    store.dispatch(addNode(node('b', 100)))
    store.dispatch(UndoActionCreators.clearHistory())

    store.dispatch(moveNodes([{ id: 'a', x: 0, y: 0 }]))
    expect(store.getState().editor.past).toHaveLength(0)

    store.dispatch(moveNodes([{ id: 'a', x: 20, y: 0 }]))
    store.dispatch(moveNodes([{ id: 'a', x: 40, y: 0 }]))
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.currentProcess?.nodes[0].position.x).toBe(20)
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.currentProcess?.nodes[0].position.x).toBe(0)

    store.dispatch(
      moveNodes([
        { id: 'a', x: 20, y: 0 },
        { id: 'b', x: 20, y: 0 },
      ])
    )
    store.dispatch(UndoActionCreators.undo())
    expect(
      store.getState().editor.present.currentProcess?.nodes.map((item) => item.position.x)
    ).toEqual([0, 100])
  })
})
