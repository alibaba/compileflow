import { configureStore } from '@reduxjs/toolkit'
import { act, renderHook } from '@testing-library/react'
import type { PropsWithChildren } from 'react'
import { Provider } from 'react-redux'
import undoable from 'redux-undo'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { updateProcess } from '@/shared/api/processes'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import type { BpmnNode, BpmnProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { db } from '../../api/processDatabase'
import { parseClipboardData } from '../../hooks/clipboardData'
import { clearDesignerClipboard, writeDesignerClipboard } from '../../hooks/clipboardStorage'
import { useClipboard } from '../../hooks/useClipboard'
import editorReducer, { createProcess, loadOperateProcess, saveProcess } from '../editorSlice'

vi.mock('@/shared/api/processes', () => ({
  getProcessByCode: vi.fn(),
  updateProcess: vi.fn(),
}))
vi.mock('antd', () => ({
  App: { useApp: () => ({ message: { warning: vi.fn(), success: vi.fn(), error: vi.fn() } }) },
}))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

const gateways = ['bpmn:ExclusiveGateway', 'bpmn:InclusiveGateway'] as const
const malformedDrafts: {
  name: string
  nodeType: BpmnNode['type']
  properties: Record<string, unknown>
}[] = [
  ...gateways.flatMap((nodeType) =>
    [false, null, 0].map((value) => ({
      name: `${nodeType} default ${String(value)}`,
      nodeType,
      properties: { default: value },
    }))
  ),
  {
    name: 'standard loop with multi-instance fields',
    nodeType: 'bpmn:ServiceTask',
    properties: {
      loopCharacteristics: {
        type: 'standard',
        testBefore: false,
        collection: 'orders',
        item: 'order',
      },
    },
  },
  {
    name: 'multi-instance loop with standard condition',
    nodeType: 'bpmn:ServiceTask',
    properties: {
      loopCharacteristics: {
        type: 'multiInstance',
        isSequential: false,
        collection: 'orders',
        item: 'order',
        loopCondition: 'never',
      },
    },
  },
]

function clipboardGraph(nodeType: string, properties: unknown) {
  const graph = parseClipboardData(
    JSON.stringify({
      modelType: 'BPMN',
      timestamp: Date.now(),
      nodes: [{ id: 'work', type: nodeType, position: { x: 0, y: 0 }, properties }],
      connections: [],
      messages: [],
    })
  )
  if (!graph) throw new Error('Expected a structurally valid clipboard graph')
  return graph
}

function definition(nodeType: string, properties: unknown): BpmnProcessDefinition {
  const graph = clipboardGraph(nodeType, properties)
  return {
    id: 'draft',
    code: 'draft',
    name: 'Draft',
    type: 'BPMN',
    nodes: graph.nodes as BpmnNode[],
    connections: graph.connections,
  }
}

describe('BPMN reference and loop representation', () => {
  it.each(gateways)('rejects object defaults at the %s serializer boundary', (nodeType) => {
    const flow = definition(nodeType, { default: { id: 'lost' } })
    const authored = structuredClone(flow)
    expect(() => generateProcessXml(flow)).toThrow()
    expect(flow).toEqual(authored)
  })

  it.each(gateways)('preserves a representable %s default reference', (nodeType) => {
    const flow = definition(nodeType, { default: 'next' })
    flow.nodes.push({
      id: 'end',
      type: 'bpmn:EndEvent',
      position: { x: 200, y: 0 },
      properties: {},
    })
    flow.connections.push({ id: 'next', sourceId: 'work', targetId: 'end' })
    const parsed = parseBpmnXml(generateProcessXml(flow))
    expect(parsed.success).toBe(true)
    expect(parsed.data?.nodes.find((node) => node.id === 'work')?.properties.default).toBe('next')
  })

  it.each([
    { type: 'standard' },
    { type: 'standard', testBefore: false, loopMaximum: 0, loopCondition: '' },
    {
      type: 'multiInstance',
      isSequential: false,
      collection: '',
      item: '',
      itemType: '',
      index: '',
      target: '',
      source: '',
    },
  ])('preserves supported loop drafts %j', (loopCharacteristics) => {
    const parsed = parseBpmnXml(
      generateProcessXml(definition('bpmn:ServiceTask', { loopCharacteristics }))
    )
    expect(parsed.success).toBe(true)
    expect(parsed.data?.nodes[0].properties.loopCharacteristics).toMatchObject(loopCharacteristics)
  })
})

describe.each(['local', 'remote'] as const)('%s pasted BPMN representation', (origin) => {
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
    const wrapper = ({ children }: PropsWithChildren) => (
      <Provider store={store}>{children}</Provider>
    )
    const { result } = renderHook(useClipboard, { wrapper })
    writeDesignerClipboard(clipboardGraph(draft.nodeType, draft.properties))
    act(() => result.current.pasteNodes())
    const authored = structuredClone(store.getState().editor.present)
    expect(authored.currentProcess?.nodes).toHaveLength(flow.nodes.length + 1)
    expect(authored.currentProcess?.nodes[flow.nodes.length]?.properties).toEqual(draft.properties)

    const resultAction = await store.dispatch(saveProcess({ createSnapshot: true }))

    expect.soft(saveProcess.rejected.match(resultAction)).toBe(true)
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
