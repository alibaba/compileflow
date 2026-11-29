import { beforeEach, describe, expect, it } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { TbbpmNode } from '@/authoring/designer/types/tbbpm'

import {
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
