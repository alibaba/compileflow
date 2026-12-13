import { configureStore } from '@reduxjs/toolkit'
import undoable from 'redux-undo'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { updateProcess } from '@/shared/api/processes'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import type { BpmnNode, UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { db } from '../../api/processDatabase'
import { parseClipboardData } from '../../hooks/clipboardData'
import editorReducer, {
  addGraph,
  createProcess,
  loadOperateProcess,
  saveProcess,
} from '../editorSlice'

vi.mock('@/shared/api/processes', () => ({
  getProcessByCode: vi.fn(),
  updateProcess: vi.fn(),
}))

const variants = [
  { type: 'TBBPM', nodeType: 'autoTask', script: false },
  { type: 'TBBPM', nodeType: 'scriptTask', script: true },
  { type: 'BPMN', nodeType: 'bpmn:ServiceTask', script: false },
  { type: 'BPMN', nodeType: 'bpmn:ScriptTask', script: true },
] as const

function pastedGraph(type: 'TBBPM' | 'BPMN', nodeType: string, properties: unknown) {
  const clipboard = parseClipboardData(
    JSON.stringify({
      modelType: type,
      timestamp: Date.now(),
      nodes: [{ id: 'work', type: nodeType, position: { x: 0, y: 0 }, properties }],
      connections: [],
      messages: [],
    })
  )
  if (!clipboard) throw new Error('Expected a structurally valid clipboard draft')
  return clipboard
}

function definition(type: 'TBBPM' | 'BPMN', nodeType: string, properties: unknown) {
  const graph = pastedGraph(type, nodeType, properties)
  const common = { id: 'draft', code: 'draft', name: 'Draft', connections: graph.connections }
  const flow: UnifiedProcessDefinition =
    type === 'BPMN'
      ? { ...common, type, nodes: graph.nodes as BpmnNode[] }
      : { ...common, type, nodes: graph.nodes as TbbpmNode[] }
  return flow
}

function actionProperties(
  variant: (typeof variants)[number],
  fields: Record<string, unknown>
): Record<string, unknown> {
  if (variant.nodeType === 'bpmn:ScriptTask') {
    return { scriptFormat: 'java', script: 'return null;', ...fields }
  }
  const invocation = variant.script
    ? { actionType: 'script', language: 'java', source: 'return null;' }
    : { actionType: 'class', className: 'example.Handler' }
  return { action: { ...invocation, ...fields } }
}

const invalidObjects = [null, false, 0, '', []]

describe.each(variants)('$nodeType malformed clipboard draft serialization', (variant) => {
  it.each(
    ['invocationPolicy', 'effectPolicy'].flatMap((field) =>
      invalidObjects.map((value) => ({ field, value }))
    )
  )('rejects a declared $field=$value instead of omitting it', ({ field, value }) => {
    const flow = definition(
      variant.type,
      variant.nodeType,
      actionProperties(variant, { [field]: value })
    )
    const before = structuredClone(flow)
    expect(() => generateProcessXml(flow)).toThrow()
    expect(flow).toEqual(before)
  })

  it.each(invalidObjects)('rejects a declared reconcileAction=%j', (reconcileAction) => {
    const flow = definition(
      variant.type,
      variant.nodeType,
      actionProperties(variant, { execution: 'effect', effectPolicy: { reconcileAction } })
    )
    expect(() => generateProcessXml(flow)).toThrow()
  })

  it('retains omitted policies and explicitly empty policy drafts', () => {
    for (const fields of [{}, { invocationPolicy: {} }, { effectPolicy: {} }]) {
      expect(() =>
        generateProcessXml(
          definition(variant.type, variant.nodeType, actionProperties(variant, fields))
        )
      ).not.toThrow()
    }
  })
})

describe('declared optional structures', () => {
  it.each(
    variants
      .filter((variant) => variant.nodeType !== 'bpmn:ScriptTask')
      .flatMap((variant) => invalidObjects.map((action) => ({ ...variant, action })))
  )('rejects $nodeType action=$action', ({ type, nodeType, action }) => {
    expect(() => generateProcessXml(definition(type, nodeType, { action }))).toThrow()
  })

  it.each(invalidObjects)('rejects a declared BPMN loop=%j', (loopCharacteristics) => {
    expect(() =>
      generateProcessXml(definition('BPMN', 'bpmn:ServiceTask', { loopCharacteristics }))
    ).toThrow()
  })

  it.each(invalidObjects)('rejects a declared foreach output=%j', (output) => {
    expect(() => generateProcessXml(definition('TBBPM', 'foreach', { output }))).toThrow()
  })

  it.each(['TBBPM', 'BPMN'] as const)('rejects %s waitOutputs=null', (type) => {
    expect(() =>
      generateProcessXml(
        definition(type, type === 'TBBPM' ? 'waitTask' : 'bpmn:ReceiveTask', { waitOutputs: null })
      )
    ).toThrow()
  })

  it('rejects a declared reconcile inputs=null', () => {
    const flow = definition('TBBPM', 'autoTask', {
      action: {
        actionType: 'class',
        effectPolicy: {
          reconcileAction: { actionType: 'class', className: 'example.Lookup', inputs: null },
        },
      },
    })
    expect(() => generateProcessXml(flow)).toThrow()
  })
})

describe.each(['TBBPM', 'BPMN'] as const)('%s malformed clipboard persistence', (type) => {
  beforeEach(async () => {
    vi.clearAllMocks()
    await db.processes.clear()
    await db.snapshots.clear()
    vi.mocked(updateProcess).mockResolvedValue({
      revision: 'new-remote-revision',
      updatedAt: '2026-11-30T00:00:00Z',
    } as Awaited<ReturnType<typeof updateProcess>>)
  })

  it.each(['local', 'remote'] as const)(
    'preserves the %s saved document, revision and dirty edits',
    async (origin) => {
      const store = configureStore({ reducer: { editor: undoable(editorReducer) } })
      const { flow } = await store.dispatch(createProcess({ type })).unwrap()
      const persisted = await db.processes.get(flow.id)
      if (origin === 'remote') {
        store.dispatch(loadOperateProcess.pending('remote-document', flow.code))
        store.dispatch(
          loadOperateProcess.fulfilled(
            { flow, operateProcessCode: flow.code, revision: 'remote-revision', warnings: [] },
            'remote-document',
            flow.code
          )
        )
      }
      const graph = pastedGraph(type, type === 'TBBPM' ? 'autoTask' : 'bpmn:ServiceTask', {
        action: {
          actionType: 'class',
          className: 'example.Handler',
          execution: 'effect',
          effectPolicy: false,
        },
      })
      store.dispatch(addGraph(graph))
      const authored = structuredClone(store.getState().editor.present)

      const result = await store.dispatch(saveProcess({ createSnapshot: true }))

      expect(saveProcess.rejected.match(result)).toBe(true)
      expect(store.getState().editor.present).toMatchObject({
        currentProcess: authored.currentProcess,
        changeToken: authored.changeToken,
        localRevision: authored.localRevision,
        operateBinding: authored.operateBinding,
        isModified: true,
        isSaving: false,
      })
      expect(await db.processes.get(flow.id)).toEqual(persisted)
      expect(await db.snapshots.count()).toBe(0)
      expect(updateProcess).not.toHaveBeenCalled()
    }
  )
})
