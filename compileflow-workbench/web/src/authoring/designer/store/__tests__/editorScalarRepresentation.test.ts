import { configureStore } from '@reduxjs/toolkit'
import { act, renderHook } from '@testing-library/react'
import { createElement, type PropsWithChildren } from 'react'
import { Provider } from 'react-redux'
import undoable from 'redux-undo'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { updateProcess } from '@/shared/api/processes'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { BpmnNode, UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { db } from '../../api/processDatabase'
import { DESIGNER_CLIPBOARD_KEY, parseClipboardData } from '../../hooks/clipboardData'
import { clearDesignerClipboard } from '../../hooks/clipboardStorage'
import { useClipboard } from '../../hooks/useClipboard'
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

vi.mock('antd', () => ({
  App: { useApp: () => ({ message: { warning: vi.fn(), success: vi.fn(), error: vi.fn() } }) },
}))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

const gatewayTypes = ['bpmn:ExclusiveGateway', 'bpmn:InclusiveGateway'] as const

interface ClipboardDraft {
  name: string
  nodeType: BpmnNode['type']
  properties: Record<string, unknown>
}

const malformedDrafts: ClipboardDraft[] = [
  {
    name: 'false script',
    nodeType: 'bpmn:ScriptTask',
    properties: { scriptFormat: 'java', script: false },
  },
  {
    name: 'object script',
    nodeType: 'bpmn:ScriptTask',
    properties: { scriptFormat: 'java', script: { source: 'lost' } },
  },
  {
    name: 'object script format',
    nodeType: 'bpmn:ScriptTask',
    properties: { scriptFormat: { language: 'lost' }, script: 'return null;' },
  },
  {
    name: 'null message reference',
    nodeType: 'bpmn:ReceiveTask',
    properties: { messageRef: null },
  },
  {
    name: 'object wait timeout',
    nodeType: 'bpmn:ReceiveTask',
    properties: { timeout: { value: 'lost' } },
  },
  {
    name: 'null policy timeout',
    nodeType: 'bpmn:ServiceTask',
    properties: {
      action: {
        actionType: 'class',
        className: 'example.Handler',
        invocationPolicy: { timeout: null },
      },
    },
  },
]

function pastedGraph(type: 'TBBPM' | 'BPMN', nodeType: string, properties: unknown) {
  const graph = parseClipboardData(
    JSON.stringify({
      modelType: type,
      timestamp: Date.now(),
      nodes: [{ id: 'work', type: nodeType, position: { x: 0, y: 0 }, properties }],
      connections: [],
      messages: [],
    })
  )
  if (!graph) throw new Error('Expected a structurally valid clipboard draft')
  return graph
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

describe('clipboard scalar representation', () => {
  it.each(malformedDrafts)('rejects $name without changing the authored draft', (draft) => {
    const flow = definition('BPMN', draft.nodeType, draft.properties)
    const authored = structuredClone(flow)
    expect(() => generateProcessXml(flow)).toThrow()
    expect(flow).toEqual(authored)
  })

  it.each(
    gatewayTypes.flatMap((nodeType) =>
      [false, 0, null, true, { flow: 'lost' }].map((defaultFlow) => ({ nodeType, defaultFlow }))
    )
  )('rejects $nodeType default=$defaultFlow before XML coercion', ({ nodeType, defaultFlow }) => {
    expect(() =>
      generateProcessXml(definition('BPMN', nodeType, { default: defaultFlow }))
    ).toThrow()
  })

  it.each(
    gatewayTypes.flatMap((nodeType) =>
      [undefined, '', 'fallback'].map((defaultFlow) => ({ nodeType, defaultFlow }))
    )
  )('preserves $nodeType default=$defaultFlow drafts', ({ nodeType, defaultFlow }) => {
    const parsed = parseBpmnXml(
      generateProcessXml(definition('BPMN', nodeType, { default: defaultFlow }))
    )
    expect(parsed.success).toBe(true)
    expect(parsed.data?.nodes[0].properties.default).toBe(defaultFlow)
  })

  it.each(['', '0', 'false', 'return null;'])('preserves script text %j', (script) => {
    const parsed = parseBpmnXml(
      generateProcessXml(definition('BPMN', 'bpmn:ScriptTask', { scriptFormat: 'java', script }))
    )
    expect(parsed.success).toBe(true)
    expect(parsed.data?.nodes[0].properties).toMatchObject({ scriptFormat: 'java', script })
  })

  it.each(['TBBPM', 'BPMN'] as const)('preserves numeric %s policy fields', (type) => {
    const policy = {
      invocationPolicy: { timeout: '', maxAttempts: 0, backoffMultiplier: 1.5 },
      effectPolicy: { maxAttempts: -1, maxReconcileAttempts: 0 },
    }
    const xml = generateProcessXml(
      definition(type, type === 'TBBPM' ? 'autoTask' : 'bpmn:ServiceTask', {
        action: { actionType: 'class', className: 'example.Handler', ...policy },
      })
    )
    const parsed = type === 'BPMN' ? parseBpmnXml(xml) : parseTbbpmXml(xml)
    expect(parsed.success).toBe(true)
    expect(parsed.data?.nodes[0].properties.action).toMatchObject(policy)
  })
})

describe('valid pasted default references', () => {
  beforeEach(async () => {
    clearDesignerClipboard()
    await db.processes.clear()
    await db.snapshots.clear()
  })

  it.each([true, false])('keeps targetCopied=%s remapping behavior', async (targetCopied) => {
    const store = configureStore({ reducer: { editor: undoable(editorReducer) } })
    await store.dispatch(createProcess({ type: 'BPMN' })).unwrap()
    const clipboard = pastedGraph('BPMN', 'bpmn:ExclusiveGateway', { default: 'fallback' })
    if (targetCopied) {
      clipboard.nodes.push({
        id: 'target',
        type: 'bpmn:ServiceTask',
        position: { x: 100, y: 0 },
        properties: {},
      })
      clipboard.connections.push({ id: 'fallback', sourceId: 'work', targetId: 'target' })
    }
    sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, JSON.stringify(clipboard))
    const wrapper = ({ children }: PropsWithChildren) =>
      createElement(Provider, { store, children })
    const hook = renderHook(useClipboard, { wrapper })

    act(() => hook.result.current.pasteNodes())

    const current = store.getState().editor.present.currentProcess!
    const gateway = current.nodes.find((node) => node.type === 'bpmn:ExclusiveGateway')!
    const mappedDefault = targetCopied ? current.connections[0].id : undefined
    expect(gateway.properties).toMatchObject({ default: mappedDefault })
    if (targetCopied) expect(mappedDefault).not.toBe('fallback')
    expect(clipboard.nodes[0].properties).toMatchObject({ default: 'fallback' })
    expect(() => generateProcessXml(current)).not.toThrow()
  })
})

describe.each(['local', 'remote'] as const)('%s clipboard scalar persistence', (origin) => {
  beforeEach(async () => {
    vi.clearAllMocks()
    clearDesignerClipboard()
    await db.processes.clear()
    await db.snapshots.clear()
    vi.mocked(updateProcess).mockResolvedValue({
      revision: 'new-remote-revision',
      updatedAt: '2026-11-30T00:00:00Z',
    } as Awaited<ReturnType<typeof updateProcess>>)
  })

  it.each(malformedDrafts)('keeps $name dirty without persisting it', async (draft) => {
    const store = configureStore({ reducer: { editor: undoable(editorReducer) } })
    const { flow } = await store.dispatch(createProcess({ type: 'BPMN' })).unwrap()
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
    store.dispatch(addGraph(pastedGraph('BPMN', draft.nodeType, draft.properties)))
    const authored = structuredClone(store.getState().editor.present)

    const result = await store.dispatch(saveProcess({ createSnapshot: true }))

    expect.soft(saveProcess.rejected.match(result)).toBe(true)
    expect.soft(store.getState().editor.present).toMatchObject({
      currentProcess: authored.currentProcess,
      changeToken: authored.changeToken,
      localRevision: authored.localRevision,
      operateBinding: authored.operateBinding,
      isModified: true,
      isSaving: false,
    })
    expect.soft(await db.processes.get(flow.id)).toEqual(persisted)
    expect.soft(await db.snapshots.count()).toBe(0)
    expect.soft(updateProcess).not.toHaveBeenCalled()
  })

  it.each(
    gatewayTypes.flatMap((nodeType) =>
      [false, 0, null, true, { flow: 'lost' }].map((defaultFlow) => ({ nodeType, defaultFlow }))
    )
  )('keeps real pasted $nodeType default=$defaultFlow dirty', async ({ nodeType, defaultFlow }) => {
    const store = configureStore({ reducer: { editor: undoable(editorReducer) } })
    const { flow } = await store.dispatch(createProcess({ type: 'BPMN' })).unwrap()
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
    sessionStorage.setItem(
      DESIGNER_CLIPBOARD_KEY,
      JSON.stringify({
        modelType: 'BPMN',
        timestamp: Date.now(),
        nodes: [
          {
            id: 'work',
            type: nodeType,
            position: { x: 0, y: 0 },
            properties: { default: defaultFlow },
          },
        ],
        connections: [],
        messages: [],
      })
    )
    const wrapper = ({ children }: PropsWithChildren) =>
      createElement(Provider, { store, children })
    const hook = renderHook(useClipboard, { wrapper })
    act(() => hook.result.current.pasteNodes())
    const authored = structuredClone(store.getState().editor.present)
    const pasted = authored.currentProcess?.nodes.find((node) => node.type === nodeType)
    expect(pasted?.id).not.toBe('work')
    expect.soft(pasted?.properties).toMatchObject({ default: defaultFlow })

    let rejected = false
    await act(async () => {
      rejected = saveProcess.rejected.match(
        await store.dispatch(saveProcess({ createSnapshot: true }))
      )
    })

    expect.soft(rejected).toBe(true)
    expect.soft(store.getState().editor.present).toMatchObject({
      currentProcess: authored.currentProcess,
      changeToken: authored.changeToken,
      localRevision: authored.localRevision,
      operateBinding: authored.operateBinding,
      isModified: true,
      isSaving: false,
    })
    expect.soft(await db.processes.get(flow.id)).toEqual(persisted)
    expect.soft(await db.snapshots.count()).toBe(0)
    expect.soft(updateProcess).not.toHaveBeenCalled()
  })
})
