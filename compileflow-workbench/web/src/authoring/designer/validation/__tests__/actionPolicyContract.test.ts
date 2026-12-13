import { expect, test } from 'vitest'

import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import { EFFECT_RECOVERY_PLAN_TYPE } from '@/shared/processes/types/effectPolicy'
import type { ProcessNode, ProcessVariable } from '@/shared/processes/types/flowDefinition'
import { visibleActionVariableTypes } from '@/shared/processes/types/visibleActionVariables'

import { validateDesignerProcess } from '../designerProcessValidation'

const variants = ['tbbpm-auto', 'tbbpm-script', 'bpmn-service', 'bpmn-script'] as const
type Variant = (typeof variants)[number]

function flowXml(variant: Variant, execution: string, policy: string, type?: string) {
  const script = variant.endsWith('script')
  const bpmn = variant.startsWith('bpmn')
  const variable = type ? `<var name="plan" dataType="${type}" inOutType="param"/>` : ''
  const qualified = (xml: string) =>
    xml.replace(/<(\/?)(var|action|code|invocationPolicy|effectPolicy)(?=[\s/>])/g, '<$1cf:$2')
  const exec = execution ? ` execution="${execution}"` : ''
  const implementation = script
    ? 'type="script" language="java"'
    : 'type="class" class="example.Send"'
  const source = script ? '<code>return 1;</code>' : ''
  const action = `<action ${implementation}${exec}>${source}${policy}</action>`
  if (!bpmn) {
    const tag = script ? 'scriptTask' : 'autoTask'
    return `<bpm code="review.action">${variable}<start id="start"><transition to="work"/></start><${tag} id="work">${action}<transition to="end"/></${tag}><end id="end"/></bpm>`
  }
  const node = script
    ? `<scriptTask id="work" scriptFormat="java"${execution ? ` cf:execution="${execution}"` : ''}><extensionElements>${qualified(policy)}</extensionElements><script>return 1;</script></scriptTask>`
    : `<serviceTask id="work"><extensionElements>${qualified(action)}</extensionElements></serviceTask>`
  return `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" targetNamespace="urn:review"><process id="review.action" isExecutable="true">${variable ? '<extensionElements>' + qualified(variable) + '</extensionElements>' : ''}<startEvent id="start"/>${node}<endEvent id="end"/><sequenceFlow id="a" sourceRef="start" targetRef="work"/><sequenceFlow id="b" sourceRef="work" targetRef="end"/></process></definitions>`
}

function validateRoundTrip(variant: Variant, execution: string, policy: string, type?: string) {
  const parse = variant.startsWith('bpmn') ? parseBpmnXml : parseTbbpmXml
  const parsed = parse(flowXml(variant, execution, policy, type))
  expect(parsed.success, parsed.error?.message).toBe(true)
  const first = validateDesignerProcess(parsed.data!)
  const reopened = parse(generateProcessXml(parsed.data!))
  expect(reopened.success, reopened.error?.message).toBe(true)
  expect(validateDesignerProcess(reopened.data!)).toEqual(first)
  return first
}

test.each(
  variants.flatMap((variant) =>
    ['', 'timeout="PT3S"', 'maxAttempts="3"'].map((attrs) => ({ variant, attrs }))
  )
)(
  'rejects $variant Effect + ordinary invocationPolicy ($attrs) without losing draft XML',
  ({ variant, attrs }) => {
    const result = validateRoundTrip(variant, 'effect', `<invocationPolicy ${attrs}/>`)
    expect(result.valid).toBe(false)
    expect(result.issues).toContainEqual(
      expect.objectContaining({
        code: 'invocationPolicy.inapplicable',
        nodeIds: ['work'],
      })
    )
  }
)

test.each(
  variants.flatMap((variant) => ['', 'replayable'].map((execution) => ({ variant, execution })))
)('keeps $variant ordinary invocationPolicy legal for $execution', ({ variant, execution }) => {
  expect(validateRoundTrip(variant, execution, '<invocationPolicy timeout="PT3S"/>').valid).toBe(
    true
  )
})

test.each(
  variants.flatMap((variant) =>
    [
      { type: undefined, code: 'effectPolicy.recoveryPlanVariableUnknown' },
      { type: 'java.lang.String', code: 'effectPolicy.recoveryPlanVariableType' },
      { type: EFFECT_RECOVERY_PLAN_TYPE, code: undefined },
    ].map((c) => ({ variant, ...c }))
  )
)('validates $variant dynamic recovery binding $type', ({ variant, type, code }) => {
  const result = validateRoundTrip(
    variant,
    'effect',
    '<effectPolicy recoveryPlanVariable="plan"/>',
    type
  )
  expect(result.valid).toBe(code === undefined)
  if (code)
    expect(result.issues).toContainEqual(expect.objectContaining({ code, nodeIds: ['work'] }))
})

test.each(variants)(
  'rejects mixed static/dynamic recovery in %s and preserves the draft',
  (variant) => {
    const result = validateRoundTrip(
      variant,
      'effect',
      '<effectPolicy recoveryPlanVariable="plan" recovery="retry" maxAttempts="2" recoveryDelay="PT1S"/>',
      EFFECT_RECOVERY_PLAN_TYPE
    )
    expect(result.valid).toBe(false)
    expect(result.issues).toContainEqual(expect.objectContaining({ code: 'effectPolicy.invalid' }))
  }
)

const position = { x: 0, y: 0 }
const policy = { recoveryPlanVariable: 'plan' }
const rootVariables: ProcessVariable[] = [
  { name: 'plans', type: `java.util.List<${EFFECT_RECOVERY_PLAN_TYPE}>`, inOutType: 'param' },
]

test('TBBPM dynamic recovery sees the enclosing foreach item, but not a sibling or index as a recovery plan', () => {
  const source = `<bpm code="review.lexical"><var name="plans" dataType="java.util.List" inOutType="param"/><start id="start"><transition to="each"/></start><foreach id="each" collection="plans" item="plan" itemType="${EFFECT_RECOVERY_PLAN_TYPE}" index="i"><transition to="end"/><start id="bodyStart"><transition to="work"/></start><autoTask id="work"><action type="class" class="example.Send" execution="effect"><effectPolicy recoveryPlanVariable="plan"/></action><transition to="bodyEnd"/></autoTask><end id="bodyEnd"/></foreach><end id="end"/></bpm>`
  const parsed = parseTbbpmXml(source)
  expect(parsed.success, parsed.error?.message).toBe(true)
  expect(validateDesignerProcess(parsed.data!).valid).toBe(true)
  const wrong = parseTbbpmXml(
    source.replace('recoveryPlanVariable="plan"', 'recoveryPlanVariable="i"')
  )
  expect(validateDesignerProcess(wrong.data!).issues).toContainEqual(
    expect.objectContaining({ code: 'effectPolicy.recoveryPlanVariableType' })
  )
  const loop = parsed.data!.nodes.find((n) => n.id === 'each')!
  const outside: ProcessNode = {
    id: 'outside',
    type: 'autoTask',
    position,
    properties: {
      action: {
        actionType: 'class',
        className: 'example.Send',
        execution: 'effect',
        effectPolicy: policy,
      },
    },
  }
  const scope = visibleActionVariableTypes(
    outside,
    new Map([
      [loop.id, loop],
      [outside.id, outside],
    ]),
    new Map(rootVariables.map((v) => [v.name, v]))
  )
  expect(scope.has('plan')).toBe(false)
})

test('BPMN action sees its own multi-instance item and distinguishes the loop index', () => {
  const source = `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" targetNamespace="urn:review"><process id="review.lexical" isExecutable="true"><extensionElements><cf:var name="plans" dataType="java.util.List" inOutType="param"/></extensionElements><startEvent id="start"/><serviceTask id="work"><extensionElements><cf:action type="class" class="example.Send" execution="effect"><cf:effectPolicy recoveryPlanVariable="plan"/></cf:action></extensionElements><multiInstanceLoopCharacteristics isSequential="true" cf:collection="plans" cf:item="plan" cf:itemType="${EFFECT_RECOVERY_PLAN_TYPE}" cf:index="i"/></serviceTask><endEvent id="end"/><sequenceFlow id="a" sourceRef="start" targetRef="work"/><sequenceFlow id="b" sourceRef="work" targetRef="end"/></process></definitions>`
  const parsed = parseBpmnXml(source)
  expect(parsed.success, parsed.error?.message).toBe(true)
  expect(validateDesignerProcess(parsed.data!).valid).toBe(true)
  const wrong = parseBpmnXml(
    source.replace('recoveryPlanVariable="plan"', 'recoveryPlanVariable="i"')
  )
  expect(validateDesignerProcess(wrong.data!).issues).toContainEqual(
    expect.objectContaining({ code: 'effectPolicy.recoveryPlanVariableType' })
  )
})

test('lexical scope traverses nested BPMN subprocesses and terminates on malformed parent cycles', () => {
  const outer: ProcessNode = {
    id: 'outer',
    type: 'bpmn:SubProcess',
    position,
    properties: {
      loopCharacteristics: {
        type: 'multiInstance',
        isSequential: true,
        collection: 'plans',
        item: 'outerPlan',
        itemType: EFFECT_RECOVERY_PLAN_TYPE,
        index: 'outerIndex',
      },
    },
  }
  const inner: ProcessNode = {
    id: 'inner',
    type: 'bpmn:SubProcess',
    position,
    parentId: 'outer',
    properties: {},
  }
  const work: ProcessNode = {
    id: 'work',
    type: 'bpmn:ServiceTask',
    position,
    parentId: 'inner',
    properties: {},
  }
  const nodes = new Map([outer, inner, work].map((node) => [node.id, node]))
  const variables = new Map(rootVariables.map((v) => [v.name, v]))
  expect([...visibleActionVariableTypes(work, nodes, variables)]).toEqual([
    ['plans', rootVariables[0].type],
    ['outerPlan', EFFECT_RECOVERY_PLAN_TYPE],
    ['outerIndex', 'int'],
  ])
  nodes.set('outer', { ...outer, parentId: 'inner' })
  expect(visibleActionVariableTypes(work, nodes, variables).get('outerPlan')).toBe(
    EFFECT_RECOVERY_PLAN_TYPE
  )
})
