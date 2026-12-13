import type { Graph } from '@antv/x6'
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { App } from 'antd'
import type { ReactElement } from 'react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store, UndoActionCreators } from '@/app/store'
import i18n, { i18nReady } from '@/shared/i18n'
import { generateBpmnXml, parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { generateTbbpmXml, parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import { createConnectionRouteFixture } from '@/test/connectionRouteFixture'
import { renderWithAntd } from '@/test/renderWithAntd'

import { DesignerProvider } from '../../context'
import { loadOperateProcess, selectCurrentProcess } from '../../store/editorSlice'
import EdgePropertiesPanel from '../EdgePropertiesPanel'

const selectedEdge = {
  id: 'conditional',
  sourceId: 'gateway',
  targetId: 'accepted',
}

const graphRef: { current: Graph | null } = { current: null }

function render(ui: ReactElement) {
  const wrap = (content: ReactElement) => (
    <DesignerProvider graphRef={graphRef}>{content}</DesignerProvider>
  )
  const result = renderWithAntd(wrap(ui))
  return { ...result, rerender: (next: ReactElement) => result.rerender(wrap(next)) }
}

function renderConnectionGraph(length = 480) {
  const { edge, graph } = createConnectionRouteFixture(selectedEdge, length)
  graphRef.current = graph
  return edge
}

function CanonicalEdgePanel() {
  const process = useAppSelector(selectCurrentProcess)
  return <EdgePropertiesPanel edge={process?.connections[0] ?? null} />
}

describe('EdgePropertiesPanel', () => {
  beforeEach(async () => {
    graphRef.current = null
    await i18nReady
    await i18n.changeLanguage('zh')
    store.dispatch(loadOperateProcess.pending('document', 'flow'))
    store.dispatch(
      loadOperateProcess.fulfilled(
        {
          flow: {
            type: 'TBBPM',
            id: 'flow',
            code: 'flow',
            name: 'Flow',
            nodes: [
              {
                id: 'gateway',
                type: 'inclusive',
                name: 'Gateway',
                position: { x: 0, y: 0 },
                properties: {},
              },
              {
                id: 'accepted',
                type: 'autoTask',
                name: 'Accepted',
                position: { x: 200, y: 0 },
                properties: {},
              },
              {
                id: 'rejected',
                type: 'autoTask',
                name: 'Rejected',
                position: { x: 200, y: 120 },
                properties: {},
              },
            ],
            connections: [
              selectedEdge,
              { id: 'fallback', sourceId: 'gateway', targetId: 'rejected' },
            ],
          },
          warnings: [],
          operateProcessCode: 'flow',
          revision: '00000000-0000-4000-8000-000000000001',
        },
        'document',
        'flow'
      )
    )
    store.dispatch(UndoActionCreators.clearHistory())
  })

  it('adds and resets a rendered path as separate undoable changes', () => {
    renderConnectionGraph()
    render(
      <Provider store={store}>
        <App>
          <CanonicalEdgePanel />
        </App>
      </Provider>
    )
    const xml = () => generateProcessXml(store.getState().editor.present.currentProcess!)
    const original = xml()
    const reset = screen.getByRole('button', { name: '重置路径' })
    expect(reset).toBeDisabled()

    fireEvent.click(screen.getByRole('button', { name: '添加折点' }))
    expect(store.getState().editor.present.currentProcess?.connections[0].waypoints).toEqual([
      { x: 80, y: 160 },
    ])
    expect(store.getState().editor.past).toHaveLength(1)
    const withPoint = xml()
    expect(withPoint).not.toBe(original)
    expect(reset).toBeEnabled()

    fireEvent.click(reset)
    expect(store.getState().editor.present.currentProcess?.connections[0].waypoints).toBeUndefined()
    expect(store.getState().editor.past).toHaveLength(2)
    expect(xml()).toBe(original)
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(xml()).toBe(withPoint)
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(xml()).toBe(original)
  })

  it('keeps an unavailable or already reset path out of the operation history', () => {
    render(
      <Provider store={store}>
        <App>
          <CanonicalEdgePanel />
        </App>
      </Provider>
    )
    const changeToken = store.getState().editor.present.changeToken
    const add = screen.getByRole('button', { name: '添加折点' })
    const reset = screen.getByRole('button', { name: '重置路径' })
    expect(add).toBeDisabled()
    expect(reset).toBeDisabled()
    fireEvent.click(add)
    fireEvent.click(reset)
    expect(store.getState().editor.present.changeToken).toBe(changeToken)
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('explains why a short path cannot accept another point without changing the document', async () => {
    renderConnectionGraph(8)
    render(
      <Provider store={store}>
        <App>
          <CanonicalEdgePanel />
        </App>
      </Provider>
    )
    const changeToken = store.getState().editor.present.changeToken
    fireEvent.click(screen.getByRole('button', { name: '添加折点' }))
    expect(
      await screen.findByText('当前路径无法再添加折点，可先移动节点或调整已有折点。')
    ).toBeVisible()
    expect(store.getState().editor.present.changeToken).toBe(changeToken)
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('does not commit a path from a stale canvas connection', () => {
    const edge = renderConnectionGraph()
    edge.setTarget({ cell: 'replaced-target' })
    render(
      <Provider store={store}>
        <App>
          <CanonicalEdgePanel />
        </App>
      </Provider>
    )
    const changeToken = store.getState().editor.present.changeToken
    fireEvent.click(screen.getByRole('button', { name: '添加折点' }))
    expect(store.getState().editor.present.changeToken).toBe(changeToken)
    expect(store.getState().editor.past).toHaveLength(0)
  })

  it('offers condition editing for TBBPM inclusive-gateway branches', () => {
    render(
      <Provider store={store}>
        <App>
          <CanonicalEdgePanel />
        </App>
      </Provider>
    )

    expect(screen.getByRole('textbox', { name: '条件表达式' })).toBeInTheDocument()
  })

  it.each(['BPMN', 'TBBPM'] as const)(
    'reorders exclusive conditions in %s with undo and XML persistence',
    (type) => {
      const flow =
        type === 'BPMN'
          ? parseBpmnXml(`<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
          targetNamespace="urn:test" expressionLanguage="urn:compileflow:java">
          <process id="flow" isExecutable="true"><subProcess id="sub">
          <startEvent id="s"/><exclusiveGateway id="g" default="fallback"/>
          <endEvent id="vip"/><endEvent id="other"/><endEvent id="normal"/>
          <sequenceFlow id="first" sourceRef="g" targetRef="vip"><conditionExpression>amount &gt; 100</conditionExpression></sequenceFlow>
          <sequenceFlow id="unrelated" sourceRef="s" targetRef="g"/>
          <sequenceFlow id="fallback" sourceRef="g" targetRef="other"/>
          <sequenceFlow id="second" sourceRef="g" targetRef="normal"><conditionExpression>amount &gt; 0</conditionExpression></sequenceFlow>
          </subProcess></process></definitions>`).data
          : parseTbbpmXml(`<bpm code="flow" name="Flow"><subBpm id="sub">
          <start id="s"><transition to="g"/></start><exclusive id="g">
          <transition to="vip" condition="amount &gt; 100"/><transition to="other"/>
          <transition to="normal" condition="amount &gt; 0"/></exclusive>
          <end id="vip"/><end id="other"/><end id="normal"/></subBpm></bpm>`).data
      if (!flow) throw new Error('Expected an editable flow')
      store.dispatch(loadOperateProcess.pending('priority', 'flow'))
      store.dispatch(
        loadOperateProcess.fulfilled(
          {
            flow,
            warnings: [],
            operateProcessCode: 'flow',
            revision: '00000000-0000-4000-8000-000000000001',
          },
          'priority',
          'flow'
        )
      )
      render(
        <Provider store={store}>
          <App>
            <EdgePropertiesPanel
              edge={flow.connections.find((edge) => edge.targetId === 'normal')!}
            />
          </App>
        </Provider>
      )
      const persistedTargets = () => {
        const current = selectCurrentProcess(store.getState())!
        const reopened =
          current.type === 'BPMN'
            ? parseBpmnXml(generateBpmnXml(current))
            : parseTbbpmXml(generateTbbpmXml(current))
        expect(reopened.success, reopened.error?.message).toBe(true)
        expect(reopened.data!.nodes.find((node) => node.id === 'g')?.parentId).toBe('sub')
        expect(reopened.data!.connections.find((edge) => edge.sourceId === 's')?.targetId).toBe('g')
        if (reopened.data!.type === 'BPMN') {
          expect(reopened.data!.nodes.find((node) => node.id === 'g')?.properties.default).toBe(
            'fallback'
          )
        }
        return reopened
          .data!.connections.filter((edge) => edge.sourceId === 'g')
          .map((edge) => edge.targetId)
      }
      expect(screen.getByRole('button', { name: '延后求值' })).toBeDisabled()
      fireEvent.click(screen.getByRole('button', { name: '提前求值' }))
      expect(persistedTargets()).toEqual(['normal', 'other', 'vip'])
      expect(screen.getByRole('button', { name: '提前求值' })).toBeDisabled()
      fireEvent.click(screen.getByRole('button', { name: '延后求值' }))
      expect(persistedTargets()).toEqual(['vip', 'other', 'normal'])
      act(() => {
        store.dispatch(UndoActionCreators.undo())
      })
      expect(persistedTargets()).toEqual(['normal', 'other', 'vip'])
    }
  )

  it('commits a complete field edit as one undoable change on blur', () => {
    render(
      <Provider store={store}>
        <App>
          <CanonicalEdgePanel />
        </App>
      </Provider>
    )

    const input = screen.getByRole('textbox', { name: '连线名称' })
    fireEvent.change(input, { target: { value: '通过' } })
    expect(store.getState().editor.present.currentProcess?.connections[0].name).toBeUndefined()

    const pastCount = store.getState().editor.past.length
    fireEvent.blur(input)
    expect(store.getState().editor.present.currentProcess?.connections[0].name).toBe('通过')
    expect(store.getState().editor.past).toHaveLength(pastCount + 1)
    const past = store.getState().editor.past
    expect(past[past.length - 1]?.currentProcess?.connections[0].name).toBeUndefined()
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(store.getState().editor.present.currentProcess?.connections[0].name).toBeUndefined()
  })

  it('discards a cancelled advanced-condition draft before reopening the same edge', async () => {
    render(
      <Provider store={store}>
        <App>
          <CanonicalEdgePanel />
        </App>
      </Provider>
    )
    fireEvent.click(screen.getByRole('button', { name: /高级编辑/ }))
    const dialog = screen.getByRole('dialog')
    fireEvent.change(within(dialog).getByRole('textbox', { name: '条件表达式' }), {
      target: { value: 'amount > 200' },
    })
    fireEvent.click(within(dialog).getByRole('button', { name: /取\s*消/ }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(store.getState().editor.present.currentProcess?.connections[0].condition).toBeUndefined()
    fireEvent.click(screen.getByRole('button', { name: /高级编辑/ }))
    expect(
      within(screen.getByRole('dialog')).getByRole('textbox', { name: '条件表达式' })
    ).toHaveValue('')
  })

  it('does not carry a cancelled draft to another edge with the same persisted condition', async () => {
    const edges = store.getState().editor.present.currentProcess!.connections
    const panel = (index: number) => (
      <Provider store={store}>
        <App>
          <EdgePropertiesPanel edge={edges[index]} />
        </App>
      </Provider>
    )
    const { rerender } = render(panel(0))
    fireEvent.click(screen.getByRole('button', { name: /高级编辑/ }))
    const dialog = screen.getByRole('dialog')
    fireEvent.change(within(dialog).getByRole('textbox', { name: '条件表达式' }), {
      target: { value: 'amount > 200' },
    })
    fireEvent.click(within(dialog).getByRole('button', { name: /取\s*消/ }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    rerender(panel(1))
    fireEvent.click(screen.getByRole('button', { name: /高级编辑/ }))
    expect(
      within(screen.getByRole('dialog')).getByRole('textbox', { name: '条件表达式' })
    ).toHaveValue('')
  })

  it('closes the advanced editor on selection change and opens a separate edit session on request', async () => {
    const edges = store.getState().editor.present.currentProcess!.connections
    const panel = (index: number) => (
      <Provider store={store}>
        <App>
          <EdgePropertiesPanel edge={edges[index]} />
        </App>
      </Provider>
    )
    const { rerender } = render(panel(0))
    fireEvent.click(screen.getByRole('button', { name: /高级编辑/ }))
    fireEvent.change(
      within(screen.getByRole('dialog')).getByRole('textbox', { name: '条件表达式' }),
      {
        target: { value: 'amount > 200' },
      }
    )
    rerender(panel(1))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    fireEvent.click(screen.getByRole('button', { name: /高级编辑/ }))
    expect(
      within(screen.getByRole('dialog')).getByRole('textbox', { name: '条件表达式' })
    ).toHaveValue('')
    expect(edges[0].condition).toBeUndefined()
    expect(edges[1].condition).toBeUndefined()
  })

  it('reopens an accepted advanced condition from the canonical edge', async () => {
    render(
      <Provider store={store}>
        <App>
          <CanonicalEdgePanel />
        </App>
      </Provider>
    )
    fireEvent.click(screen.getByRole('button', { name: /高级编辑/ }))
    const dialog = screen.getByRole('dialog')
    fireEvent.change(within(dialog).getByRole('textbox', { name: '条件表达式' }), {
      target: { value: 'amount > 200' },
    })
    fireEvent.click(within(dialog).getByRole('button', { name: /确\s*认/ }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(store.getState().editor.present.currentProcess?.connections[0].condition).toBe(
      'amount > 200'
    )
    fireEvent.click(screen.getByRole('button', { name: /高级编辑/ }))
    expect(
      within(screen.getByRole('dialog')).getByRole('textbox', { name: '条件表达式' })
    ).toHaveValue('amount > 200')
  })
})
