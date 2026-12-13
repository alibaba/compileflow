import { configureStore } from '@reduxjs/toolkit'
import undoable from 'redux-undo'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { getProcessByCode, updateProcess } from '@/shared/api/processes'
import type { ProcessDefinition, ProcessModelType } from '@/shared/contracts'
import * as flowXml from '@/shared/processes/serialization/flowXml'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'

import { db } from '../../api/processDatabase'
import editorReducer, {
  addNode,
  createProcess,
  loadOperateProcess,
  loadProcess,
  saveProcess,
  selectCurrentProcessXml,
  updateNode,
} from '../editorSlice'

vi.mock('@/shared/api/processes', () => ({ getProcessByCode: vi.fn(), updateProcess: vi.fn() }))

function remoteDraft(type: ProcessModelType): ProcessDefinition {
  return {
    code: 'draft',
    name: 'Bound draft',
    type,
    xml: generateProcessXml({
      id: 'draft',
      code: 'draft',
      name: 'Bound draft',
      type,
      nodes: [],
      connections: [],
    }),
    revision: '00000000-0000-4000-8000-000000000001',
    createdAt: '2026-11-09T00:00:00.000Z',
    updatedAt: '2026-11-09T00:00:00.000Z',
    createdBy: 'author',
    tags: [],
  }
}

describe('save and reload authoring state', () => {
  beforeEach(async () => {
    vi.resetAllMocks()
    await db.processes.clear()
    await db.snapshots.clear()
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'shares validated %s XML between preview and save, but never across content edits',
    async (type) => {
      const store = configureStore({ reducer: { editor: undoable(editorReducer) } })
      const { flow } = await store.dispatch(createProcess({ type })).unwrap()
      const generate = vi.spyOn(flowXml, 'generateProcessXml')
      try {
        const original = selectCurrentProcessXml(store.getState())
        expect(original.error).toBeNull()
        expect(selectCurrentProcessXml(store.getState())).toBe(original)
        expect(generate).toHaveBeenCalledTimes(1)
        await store.dispatch(saveProcess(undefined)).unwrap()
        expect(generate).toHaveBeenCalledTimes(1)
        expect((await db.processes.get(flow.id))?.definition).toBe(original.xml)

        store.dispatch(
          addNode({
            id: 'new-node',
            type: type === 'BPMN' ? 'bpmn:CallActivity' : 'waitTask',
            name: 'Changed',
            position: { x: 10, y: 20 },
            properties: {},
          })
        )
        const edited = selectCurrentProcessXml(store.getState())
        expect(edited.error).toBeNull()
        expect(edited.xml).toContain('id="new-node"')
        expect(generate).toHaveBeenCalledTimes(2)
        await store.dispatch(saveProcess(undefined)).unwrap()
        expect(generate).toHaveBeenCalledTimes(2)
        expect((await db.processes.get(flow.id))?.definition).toBe(edited.xml)

        store.dispatch(
          updateNode({
            documentRequestId: store.getState().editor.present.documentRequestId,
            id: 'new-node',
            updates: { name: 'invalid\u0000name' },
          })
        )
        const invalid = selectCurrentProcessXml(store.getState())
        expect(invalid.error).toBeInstanceOf(Error)
        expect(invalid.xml).toBe('')
        expect(generate).toHaveBeenCalledTimes(3)
        await expect(store.dispatch(saveProcess(undefined)).unwrap()).rejects.toMatchObject({
          message: invalid.error!.message,
        })
        expect(generate).toHaveBeenCalledTimes(3)
        expect((await db.processes.get(flow.id))?.definition).toBe(edited.xml)
        expect(store.getState().editor.present.isModified).toBe(true)
      } finally {
        generate.mockRestore()
      }
    }
  )

  it.each(['TBBPM', 'BPMN'] as const)(
    'saves and reopens an unfinished %s node, then persists its completed configuration',
    async (type) => {
      const store = configureStore({ reducer: { editor: undoable(editorReducer) } })
      const { flow } = await store
        .dispatch(createProcess({ type, name: 'Save regression' }))
        .unwrap()
      const previousRevision = store.getState().editor.present.localRevision
      store.dispatch(
        addNode({
          id: 'unfinished',
          type: type === 'BPMN' ? 'bpmn:CallActivity' : 'waitTask',
          position: { x: 10, y: 10 },
          properties: {},
        })
      )

      await store.dispatch(saveProcess({ createSnapshot: true })).unwrap()

      expect(store.getState().editor.present.isModified).toBe(false)
      expect(store.getState().editor.present.localRevision).not.toBe(previousRevision)
      const persisted = await db.processes.get(flow.id)
      expect(persisted?.definition).toContain('id="unfinished"')
      const snapshots = await db.snapshots.where('processId').equals(flow.id).toArray()
      expect(snapshots).toHaveLength(1)
      expect(snapshots[0].definition).toBe(persisted?.definition)

      const unfinished = await store.dispatch(loadProcess(flow.id)).unwrap()
      const reopenedNode = unfinished.flow.nodes.find((node) => node.id === 'unfinished')
      expect(reopenedNode).toBeDefined()
      if (reopenedNode?.type === 'bpmn:CallActivity') {
        expect(reopenedNode.properties.calledElement).toBeUndefined()
      } else if (reopenedNode?.type === 'waitTask') {
        expect(reopenedNode.properties.event).toBeUndefined()
      }
      expect(reopenedNode?.type).toBe(type === 'BPMN' ? 'bpmn:CallActivity' : 'waitTask')

      const completedProperties =
        type === 'BPMN' ? { calledElement: 'child', version: 'v1' } : { event: 'ready' }
      store.dispatch(
        updateNode({
          documentRequestId: store.getState().editor.present.documentRequestId,
          id: 'unfinished',
          updates: { properties: completedProperties },
        })
      )
      await store.dispatch(saveProcess({ createSnapshot: false })).unwrap()
      const completed = await store.dispatch(loadProcess(flow.id)).unwrap()

      expect(
        completed.flow.nodes.find((node) => node.id === 'unfinished')?.properties
      ).toMatchObject(completedProperties)
      expect(store.getState().editor.present.isModified).toBe(false)
      expect(await db.snapshots.count()).toBe(1)
    }
  )

  it.each(['TBBPM', 'BPMN'] as const)(
    'keeps the previous %s save and dirty state when a value cannot be represented in XML',
    async (type) => {
      const store = configureStore({ reducer: { editor: undoable(editorReducer) } })
      const { flow } = await store.dispatch(createProcess({ type })).unwrap()
      const persisted = await db.processes.get(flow.id)
      store.dispatch(
        addNode({
          id: 'invalid-text',
          type: type === 'BPMN' ? 'bpmn:CallActivity' : 'waitTask',
          name: 'invalid\u0000name',
          position: { x: 0, y: 0 },
          properties: {},
        })
      )

      await expect(
        store.dispatch(saveProcess({ createSnapshot: true })).unwrap()
      ).rejects.toMatchObject({ message: expect.any(String) })

      expect(await db.processes.get(flow.id)).toEqual(persisted)
      expect(await db.snapshots.count()).toBe(0)
      expect(store.getState().editor.present.isModified).toBe(true)
      expect(store.getState().editor.present.localRevision).toBe(persisted?.revision)
    }
  )

  it.each(['TBBPM', 'BPMN'] as const)(
    'saves the unfinished %s XML to its bound draft and reopens that same document',
    async (type) => {
      let remote = remoteDraft(type)
      vi.mocked(getProcessByCode).mockImplementation(async () => remote)
      vi.mocked(updateProcess).mockImplementation(async (code, request) => {
        expect(code).toBe(remote.code)
        expect(request.expectedRevision).toBe(remote.revision)
        remote = {
          ...remote,
          xml: request.xml,
          name: request.name,
          description: request.description,
          tags: request.tags,
          revision: '00000000-0000-4000-8000-000000000002',
          updatedAt: '2026-11-09T00:00:01.000Z',
        }
        return remote
      })
      const store = configureStore({ reducer: { editor: undoable(editorReducer) } })
      await store.dispatch(loadOperateProcess('draft')).unwrap()
      store.dispatch(
        addNode({
          id: 'unfinished',
          type: type === 'BPMN' ? 'bpmn:CallActivity' : 'waitTask',
          position: { x: 0, y: 0 },
          properties: {},
        })
      )

      await store.dispatch(saveProcess()).unwrap()

      expect(updateProcess).toHaveBeenCalledOnce()
      expect(remote.xml).toContain('id="unfinished"')
      expect(store.getState().editor.present.operateBinding?.revision).toBe(remote.revision)
      expect(store.getState().editor.present.isModified).toBe(false)
      const reopened = await store.dispatch(loadOperateProcess('draft')).unwrap()
      expect(reopened.flow.nodes.find((node) => node.id === 'unfinished')?.type).toBe(
        type === 'BPMN' ? 'bpmn:CallActivity' : 'waitTask'
      )
      expect(reopened.revision).toBe(remote.revision)
      expect(await db.processes.count()).toBe(0)
      expect(await db.snapshots.count()).toBe(0)
    }
  )

  it('rejects unrepresentable XML before making a bound Operate update', async () => {
    const remote = remoteDraft('TBBPM')
    vi.mocked(getProcessByCode).mockResolvedValue(remote)
    const store = configureStore({ reducer: { editor: undoable(editorReducer) } })
    await store.dispatch(loadOperateProcess('draft')).unwrap()
    store.dispatch(
      addNode({
        id: 'invalid-text',
        type: 'waitTask',
        name: 'invalid\u0000name',
        position: { x: 0, y: 0 },
        properties: {},
      })
    )

    await expect(store.dispatch(saveProcess()).unwrap()).rejects.toMatchObject({
      message: expect.any(String),
    })

    expect(updateProcess).not.toHaveBeenCalled()
    expect(store.getState().editor.present.isModified).toBe(true)
    expect(store.getState().editor.present.operateBinding?.revision).toBe(remote.revision)
  })
})
