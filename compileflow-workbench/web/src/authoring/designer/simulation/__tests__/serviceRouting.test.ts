import { it, expect } from 'vitest'

import {
  createSimulationEngine,
  ExecutionState,
} from '@/authoring/designer/simulation/ProcessSimulationEngine'
import { validateDesignerProcess } from '@/authoring/designer/validation/designerProcessValidation'
import { generateBpmnXml, parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'

function xml(id: string, fallback = true, loop = '') {
  return `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
   xmlns:cf="http://www.compileflow.org" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
   targetNamespace="urn:compileflow:simulation">
    <bpmn:process id="ReviewCharge" name="ReviewCharge" isExecutable="true">
      <bpmn:extensionElements>
        <cf:var name="charge_result" dataType="java.lang.String" inOutType="param"/>
      </bpmn:extensionElements>
      <bpmn:startEvent id="start"/>
      <bpmn:serviceTask id="${id}" name="Charge">
        <bpmn:extensionElements><cf:action type="class" class="example.Charge" method="run"/></bpmn:extensionElements>
        ${loop}
      </bpmn:serviceTask>
      <bpmn:exclusiveGateway id="split" ${fallback ? 'default="edgeB"' : ''}/>
      <bpmn:serviceTask id="A" name="Approve">
        <bpmn:extensionElements><cf:action type="class" class="example.Approve" method="run"/></bpmn:extensionElements>
      </bpmn:serviceTask>
      <bpmn:serviceTask id="B" name="Reject">
        <bpmn:extensionElements><cf:action type="class" class="example.Reject" method="run"/></bpmn:extensionElements>
      </bpmn:serviceTask>
      <bpmn:exclusiveGateway id="merge"/>
      <bpmn:endEvent id="end"/>
      <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="${id}"/>
      <bpmn:sequenceFlow id="go" sourceRef="${id}" targetRef="split"/>
      <bpmn:sequenceFlow id="edgeA" sourceRef="split" targetRef="A">
        <bpmn:conditionExpression xsi:type="bpmn:tFormalExpression" language="java">${fallback ? 'charge_result == null' : 'false'}</bpmn:conditionExpression>
      </bpmn:sequenceFlow>
      <bpmn:sequenceFlow id="edgeB" sourceRef="split" targetRef="B"/>
      <bpmn:sequenceFlow id="joinA" sourceRef="A" targetRef="merge"/>
      <bpmn:sequenceFlow id="joinB" sourceRef="B" targetRef="merge"/>
      <bpmn:sequenceFlow id="finish" sourceRef="merge" targetRef="end"/>
    </bpmn:process>
  </bpmn:definitions>`
}

it.each(['start', 'continue', 'step'])(
  'preserves charge_result and the selected branch on %s',
  async (mode) => {
    const parsed = parseBpmnXml(xml('charge'))
    expect(validateDesignerProcess(parsed.data!).valid).toBe(true)
    const engine = createSimulationEngine(parsed.data!)
    if (mode !== 'start') engine.addBreakpoint('charge')
    await engine.start({ charge_result: null })
    if (mode === 'step') await engine.stepNext()
    if (mode !== 'start') await engine.continue()
    expect(engine.getState()).toBe(ExecutionState.TRACED)
    expect(
      engine
        .getEvents()
        .filter((e) => e.serviceTrace)
        .map((e) => e.nodeId)
    ).toEqual(['charge', 'A'])
    expect([...engine.getContext().variables.entries()]).toEqual([['charge_result', null]])
    const edges = engine
      .getEvents()
      .filter((e) => e.type === 'edge-traverse')
      .map((e) => e.connectionId)
    expect(edges).toContain('edgeA')
    expect(edges).not.toContain('edgeB')
  }
)

it.each(['start', 'continue', 'stepNext'] as const)(
  'stops before a downstream branch can consume a default instead of a service output on %s',
  async (mode) => {
    const parsed = parseBpmnXml(
      xml('charge')
        .replace('inOutType="param"', 'inOutType="inner" defaultValue="pending"')
        .replace(
          'class="example.Charge" method="run"/>',
          'class="example.Charge" method="run"><cf:output target="charge_result" dataType="String"/></cf:action>'
        )
    )
    expect(validateDesignerProcess(parsed.data!).valid).toBe(true)
    const engine = createSimulationEngine(parsed.data!)
    if (mode !== 'start') engine.addBreakpoint('charge')
    const result = await engine.start()
    const error = 'SIM_ERROR_SERVICE_SEMANTICS_UNSUPPORTED:charge'
    if (mode === 'start') expect(result.error).toBe(error)
    else await expect(engine[mode]()).rejects.toThrow(error)
    expect(engine.getState()).toBe(ExecutionState.ERROR)
    expect(engine.getContext().path).toEqual(['start', 'charge'])
    expect(engine.getContext().variables.get('charge_result')).toBe('pending')
    expect(engine.getEvents().some((e) => e.serviceTrace || e.type === 'variable-change')).toBe(
      false
    )
  }
)

it.each(['', 'default="missing"', 'default="edgeA"'])(
  'rejects invalid BPMN fallback %s',
  async (attribute) => {
    const parsed = parseBpmnXml(
      xml('collect', false).replace('id="split"', 'id="split" ' + attribute)
    )
    expect(validateDesignerProcess(parsed.data!).valid).toBe(false)
    const result = await createSimulationEngine(parsed.data!).start({ charge_result: null })
    expect(result.error).toBe('SIM_ERROR_ROUTING_UNSUPPORTED:split')
    expect(result.context.path).not.toContain('B')
  }
)

it.each([
  '<bpmn:standardLoopCharacteristics id="retryLoop" loopMaximum="3"/>',
  '<bpmn:multiInstanceLoopCharacteristics id="retryLoop" isSequential="true" cf:collection="items" cf:item="item"/>',
])('preserves the loop ID and enforces global uniqueness for %s', (loop) => {
  const parsed = parseBpmnXml(xml('collect', true, loop))
  const reopened = parseBpmnXml(generateBpmnXml(parsed.data!))
  const task = reopened.data!.nodes.find((n) => n.id === 'collect')!
  expect(task.properties.loopCharacteristics?.id).toBe('retryLoop')
  task.properties.loopCharacteristics!.id = 'edgeA'
  expect(() => generateBpmnXml(reopened.data!)).toThrow(/Duplicate BPMN id: edgeA/)
})
