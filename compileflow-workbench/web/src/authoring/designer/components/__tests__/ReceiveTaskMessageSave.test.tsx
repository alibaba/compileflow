import { fireEvent, render, screen, act, renderHook } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { it, expect } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import { processStorage } from '@/authoring/designer/api/processStorage'
import BpmnPropertiesPanel from '@/authoring/designer/components/BpmnPropertiesPanel'
import { useClipboard } from '@/authoring/designer/hooks/useClipboard'
import {
  loadProcess,
  saveProcess,
  selectCurrentProcessXml,
  moveNodes,
  updateConnection,
} from '@/authoring/designer/store/editorSlice'
import { selectNode } from '@/authoring/designer/store/uiSlice'
import { validateDesignerProcess } from '@/authoring/designer/validation/designerProcessValidation'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'

function flow() {
  const model = store.getState().editor.present.currentProcess
  if (model?.type !== 'BPMN') throw new Error('Expected an open BPMN process')
  return model
}

async function seed(code: string, nested = false) {
  const task = nested
    ? '<bpmn:subProcess id="wait" name="container"><bpmn:startEvent id="a"/><bpmn:endEvent id="b"/><bpmn:sequenceFlow id="inner" sourceRef="a" targetRef="b"/></bpmn:subProcess>'
    : '<bpmn:receiveTask id="wait" name="Wait" messageRef="initialMsg"/>'
  const definition =
    '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" id="model" targetNamespace="urn:compileflow:probe"><bpmn:message id="initialMsg" name="initialEvent"/><bpmn:process id="' +
    code +
    '" name="' +
    code +
    '" isExecutable="true"><bpmn:startEvent id="start"/>' +
    task +
    '<bpmn:endEvent id="end"/><bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="wait"/><bpmn:sequenceFlow id="exit" sourceRef="wait" targetRef="end"/></bpmn:process></bpmn:definitions>'
  const id = 'id-' + code
  await processStorage.createProcess({
    id,
    code,
    name: code,
    type: 'BPMN',
    definition,
    createdAt: Date.now(),
    updatedAt: Date.now(),
  })
  await store.dispatch(loadProcess(id)).unwrap()
  store.dispatch(selectNode('wait'))
  store.dispatch(UndoActionCreators.clearHistory())
  expect(selectCurrentProcessXml(store.getState()).xml.length).toBeGreaterThan(0)
  return id
}

it('repairs invalid and conflicting message IDs, then saves both the new reference and declaration', async () => {
  const id = await seed('ReviewCharge')
  const view = render(
    <Provider store={store}>
      <App>
        <BpmnPropertiesPanel />
      </App>
    </Provider>
  )
  function enter(value: string) {
    const field = screen.getByRole('combobox', { name: /messageRef|messageId/i })
    fireEvent.focus(field)
    fireEvent.change(field, { target: { value } })
    fireEvent.blur(field)
  }
  for (const bad of ['ReviewCharge', 'model', 'wait', 'enter', 'wrong id']) {
    enter(bad)
    expect(flow().messages?.map((m) => m.id)).toEqual(['initialMsg'])
    expect(validateDesignerProcess(flow()).valid).toBe(false)
    expect(screen.getByRole('textbox', { name: /eventName|事件名/i })).toBeDisabled()
  }
  enter(' ValidMessage ')
  view.unmount()
  expect(validateDesignerProcess(flow()).valid).toBe(true)
  store.dispatch(UndoActionCreators.undo())
  expect(flow().messages?.map((m) => m.id)).toEqual(['initialMsg'])
  expect(flow().nodes.find((n) => n.id === 'wait')?.properties.messageRef).toBe('wrong id')
  store.dispatch(UndoActionCreators.redo())
  await store.dispatch(saveProcess(undefined)).unwrap()
  await store.dispatch(loadProcess(id)).unwrap()
  expect(flow().nodes.find((n) => n.id === 'wait')?.properties.messageRef).toBe('ValidMessage')
  expect(flow().messages).toEqual([
    { id: 'initialMsg', name: 'initialEvent' },
    { id: 'ValidMessage', name: 'ValidMessage' },
  ])
}, 15000)

it('reports message declarations colliding with the process and definitions', async () => {
  await seed('CheckCharge')
  const messages = ['CheckCharge', 'model'].map((id) => ({ id, name: id }))
  const { issues } = validateDesignerProcess({ ...flow(), messages })
  expect(issues.filter((issue) => issue.code === 'bpmn.message.idCollision')).toHaveLength(2)
})

it('places consecutive copies at distinct coordinates, with independent messages', async () => {
  await seed('Paste')
  const view = renderHook(useClipboard, {
    wrapper: ({ children }) => (
      <Provider store={store}>
        <App>{children}</App>
      </Provider>
    ),
  })
  act(() => {
    view.result.current.copyNodes(['wait'])
    view.result.current.pasteNodes()
    view.result.current.pasteNodes()
  })
  view.unmount()
  const [a, b] = flow().nodes.slice(-2)
  expect(a.id).not.toBe(b.id)
  expect(a.position).not.toEqual(b.position)
  expect(a.properties.messageRef).not.toBe(b.properties.messageRef)
  expect(store.getState().ui.selectedNodeId).toBe(b.id)
})

it('moves internal bends with the sub-process and restores them in one undo', async () => {
  await seed('SubProcessMove', true)
  const original = [{ x: 230, y: 240 }]
  store.dispatch(updateConnection({ id: 'inner', updates: { waypoints: original } }))
  const before = flow()
  const parent = before.nodes.find((n) => n.id === 'wait')!
  store.dispatch(
    moveNodes([{ id: 'wait', x: parent.position.x + 500, y: parent.position.y + 100 }])
  )
  const xml = selectCurrentProcessXml(store.getState()).xml
  const after = parseBpmnXml(xml).data!
  for (const id of ['a', 'b']) {
    const pos = before.nodes.find((n) => n.id === id)!.position
    expect(after.nodes.find((n) => n.id === id)!.position).toEqual({
      x: pos.x + 500,
      y: pos.y + 100,
    })
  }
  expect(after.connections.find((c) => c.id === 'inner')?.waypoints).toEqual([{ x: 730, y: 340 }])
  store.dispatch(UndoActionCreators.undo())
  expect(flow().connections.find((c) => c.id === 'inner')?.waypoints).toEqual(original)
  const a = before.nodes.find((n) => n.id === 'a')!
  store.dispatch(moveNodes([{ id: 'a', x: a.position.x + 80, y: a.position.y }]))
  expect(flow().connections.find((c) => c.id === 'inner')?.waypoints).toEqual(original)
})
