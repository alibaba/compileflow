import { fireEvent, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import { generateBpmnXml, parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import type { LoopCharacteristics } from '@/shared/processes/types/bpmnNodeTypes'
import type { BpmnProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { validateDesignerProcess } from '../../validation/designerProcessValidation'
import ReceiveTaskPropertiesTab from '../properties/ReceiveTaskPropertiesTab'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/app/hooks', () => ({
  useAppDispatch: () => vi.fn(),
  useAppSelector: () => ({
    variables: [{ name: 'delays', type: 'java.util.List<java.time.Duration>', inOutType: 'param' }],
    messages: [{ id: 'message', name: 'approved' }],
  }),
}))

const cases: { name: string; loop: LoopCharacteristics; xml: string }[] = [
  {
    name: 'standard',
    loop: { type: 'standard', testBefore: false, loopMaximum: 2 },
    xml: '<bpmn:standardLoopCharacteristics testBefore="false" loopMaximum="2"/>',
  },
  {
    name: 'sequential multi-instance',
    loop: {
      type: 'multiInstance',
      isSequential: true,
      collection: 'delays',
      item: 'delay',
      itemType: 'java.time.Duration',
    },
    xml: '<bpmn:multiInstanceLoopCharacteristics isSequential="true" cf:collection="delays" cf:item="delay" cf:itemType="java.time.Duration"/>',
  },
  {
    name: 'parallel multi-instance',
    loop: {
      type: 'multiInstance',
      isSequential: false,
      collection: 'delays',
      item: 'delay',
      itemType: 'java.time.Duration',
    },
    xml: '<bpmn:multiInstanceLoopCharacteristics isSequential="false" cf:collection="delays" cf:item="delay" cf:itemType="java.time.Duration"/>',
  },
]

function flow(loop: LoopCharacteristics): BpmnProcessDefinition {
  return {
    type: 'BPMN',
    id: 'receiveLoop',
    code: 'receiveLoop',
    name: 'Receive loop',
    variables: [{ name: 'delays', type: 'java.util.List<java.time.Duration>', inOutType: 'param' }],
    messages: [{ id: 'message', name: 'approved' }],
    nodes: [
      { id: 'start', type: 'bpmn:StartEvent', position: { x: 0, y: 0 }, properties: {} },
      {
        id: 'receive',
        type: 'bpmn:ReceiveTask',
        position: { x: 100, y: 0 },
        properties: { messageRef: 'message', timeout: 'PT1S', loopCharacteristics: loop },
      },
      { id: 'end', type: 'bpmn:EndEvent', position: { x: 300, y: 0 }, properties: {} },
    ],
    connections: [
      { id: 'enter', sourceId: 'start', targetId: 'receive' },
      { id: 'leave', sourceId: 'receive', targetId: 'end' },
    ],
  }
}

function source(loop: string): string {
  return `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
      xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test">
    <bpmn:message id="message" name="approved"/>
    <bpmn:process id="receiveLoop" name="Receive loop" isExecutable="true">
      <bpmn:extensionElements>
        <cf:var name="delays" dataType="java.util.List&lt;java.time.Duration&gt;" inOutType="param"/>
      </bpmn:extensionElements>
      <bpmn:startEvent id="start"/>
      <bpmn:receiveTask id="receive" messageRef="message" cf:timeout="PT1S">
        ${loop}
      </bpmn:receiveTask>
      <bpmn:endEvent id="end"/>
      <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="receive"/>
      <bpmn:sequenceFlow id="leave" sourceRef="receive" targetRef="end"/>
    </bpmn:process>
  </bpmn:definitions>`
}

describe('ReceiveTask loop support', () => {
  // Standard and sequential loops are exercised directly on ReceiveTask by
  // DurableBpmnProfileCoverageTest and TimeDeclarationDifferentialTest, with recovery.
  // Parallel loops follow the common Activity -> ForEach(PARALLEL) -> Await lowering.
  it.each(cases)('imports and reopens a $name receive loop', ({ loop, xml }) => {
    const parsed = parseBpmnXml(source(xml))
    expect(parsed.success, parsed.error?.message).toBe(true)
    expect(validateDesignerProcess(parsed.data!)).toMatchObject({ valid: true, issues: [] })

    const reopened = parseBpmnXml(generateBpmnXml(parsed.data!))
    expect(reopened.success, reopened.error?.message).toBe(true)
    expect(reopened.data?.nodes.find((node) => node.id === 'receive')?.properties).toMatchObject({
      messageRef: 'message',
      timeout: 'PT1S',
      loopCharacteristics: loop,
    })
  })

  it.each(cases)('validates and exports an authored $name receive loop', ({ loop }) => {
    const authored = flow(loop)
    expect(validateDesignerProcess(authored)).toMatchObject({ valid: true, issues: [] })
    const parsed = parseBpmnXml(generateBpmnXml(authored))
    expect(parsed.success, parsed.error?.message).toBe(true)
    expect(
      parsed.data?.nodes.find((node) => node.id === 'receive')?.properties.loopCharacteristics
    ).toMatchObject(loop)
  })

  it('edits an imported standard loop while retaining its Wait declaration', () => {
    const node = flow(cases[0].loop).nodes[1]
    const onUpdate = vi.fn()
    renderWithAntd(<ReceiveTaskPropertiesTab node={node} onUpdate={onUpdate} />)

    fireEvent.change(screen.getByRole('spinbutton', { name: 'designer.props.bpmnLoop.maximum' }), {
      target: { value: '3' },
    })
    expect(onUpdate).toHaveBeenLastCalledWith('receive', {
      loopCharacteristics: { type: 'standard', testBefore: false, loopMaximum: 3 },
    })
  })
})
