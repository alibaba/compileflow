import { describe, expect, it } from 'vitest'

import { generateBpmnXml, parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateTbbpmXml, parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { InputMapping, VariableMapping } from '@/shared/processes/types/action'

import { parseClipboardData } from '../../hooks/clipboardData'
import { validateDesignerProcess } from '../designerProcessValidation'

function definition(
  model: 'TBBPM' | 'BPMN',
  processCall: boolean,
  binding: Pick<InputMapping, 'source' | 'value' | 'metadata'>
) {
  const type = processCall ? '' : 'dataType="java.lang.String"'
  const input = `<input target="value" ${type} source="request"/>`
  const parsed =
    model === 'TBBPM'
      ? parseTbbpmXml(`<bpm code="mapping">
        <var name="request" dataType="java.lang.String" inOutType="param"/>
        <start id="start"><transition to="task"/></start>
        ${
          processCall
            ? `<bpmCall id="task" code="child" classpath="child.bpm">
              <transition to="end"/>${input}</bpmCall>`
            : `<autoTask id="task"><transition to="end"/>
              <action type="class" class="example.Task" method="execute">${input}</action>
            </autoTask>`
        }
        <end id="end"/>
      </bpm>`)
      : parseBpmnXml(`<bpmn:definitions
        xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
        xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test">
        <bpmn:process id="mapping" isExecutable="true">
          <bpmn:extensionElements>
            <cf:var name="request" dataType="java.lang.String" inOutType="param"/>
          </bpmn:extensionElements>
          <bpmn:startEvent id="start"/>
          ${
            processCall
              ? `<bpmn:callActivity id="task" calledElement="child" cf:classpath="child.bpmn">
                <bpmn:extensionElements>${input.replace('<input', '<cf:input')}</bpmn:extensionElements>
              </bpmn:callActivity>`
              : `<bpmn:serviceTask id="task"><bpmn:extensionElements>
                <cf:action type="class" class="example.Task" method="execute">
                  ${input.replace('<input', '<cf:input')}
                </cf:action>
              </bpmn:extensionElements></bpmn:serviceTask>`
          }
          <bpmn:endEvent id="end"/>
          <bpmn:sequenceFlow id="enter" sourceRef="start" targetRef="task"/>
          <bpmn:sequenceFlow id="leave" sourceRef="task" targetRef="end"/>
        </bpmn:process>
      </bpmn:definitions>`)
  expect(parsed.success, parsed.error?.message).toBe(true)
  if (!parsed.data) throw new Error('Expected a parseable draft')
  const flow = parsed.data
  const mappings = processCall
    ? flow.type === 'TBBPM'
      ? flow.nodes.find((node) => node.id === 'task')?.properties.callMappings
      : flow.nodes.find((node) => node.id === 'task')?.properties.mappings
    : flow.nodes.find((node) => node.id === 'task')?.properties.action?.mappings
  applyInputBinding(mappings?.[0], binding)
  return flow
}

function applyInputBinding(
  mapping: VariableMapping | undefined,
  binding: Pick<InputMapping, 'source' | 'value' | 'metadata'>
): void {
  if (!mapping || mapping.direction !== 'input') throw new Error('Expected an input mapping')
  // Property editors can leave a valid imported mapping incomplete in memory.
  delete mapping.source
  delete mapping.value
  delete mapping.metadata
  Object.assign(mapping, binding)
}

describe.each(['TBBPM', 'BPMN'] as const)('%s input mapping validation', (model) => {
  describe.each([false, true])('process call: %s', (processCall) => {
    it.each([{}, { source: '' }, { source: ' ' }])(
      'reports an edited input with neither a usable source nor a default: %j',
      (binding) => {
        const result = validateDesignerProcess(definition(model, processCall, binding))
        expect(result.valid).toBe(false)
        expect(result.issues).toEqual(
          expect.arrayContaining([
            expect.objectContaining({
              type: 'property',
              code: `${model.toLowerCase()}.mapping.incomplete`,
              nodeIds: ['task'],
            }),
          ])
        )
      }
    )

    it.each([{ value: '' }, { source: 'request' }])(
      'accepts an explicitly supplied input value: %j',
      (binding) => {
        expect(validateDesignerProcess(definition(model, processCall, binding))).toMatchObject({
          valid: true,
          issues: [],
        })
      }
    )
  })
})

describe.each(['TBBPM', 'BPMN'] as const)('%s Effect metadata boundaries', (model) => {
  it('rejects metadata for a process call', () => {
    const result = validateDesignerProcess(definition(model, true, { metadata: 'effectId' }))
    expect(result.valid).toBe(false)
    expect(result.issues.map((issue) => issue.code)).toContain('mapping.inapplicableMetadata')
  })

  it.each([{ source: 'request' }, { value: '' }])(
    'rejects competing input sources: %j',
    (binding) => {
      const result = validateDesignerProcess(
        definition(model, false, { ...binding, metadata: 'effectId' })
      )
      expect(result.valid).toBe(false)
      expect(result.issues.map((issue) => issue.code)).toContain('mapping.inapplicableMetadata')
    }
  )
})

function definitionWithClipboardMappings(
  model: 'TBBPM' | 'BPMN',
  processCall: boolean,
  mappings: unknown[]
) {
  const flow = definition(model, processCall, { source: 'request' })
  const node = flow.nodes.find((candidate) => candidate.id === 'task')
  if (!node) throw new Error('Expected a task node')
  const properties = processCall
    ? { ...node.properties, [model === 'TBBPM' ? 'callMappings' : 'mappings']: mappings }
    : { ...node.properties, action: { ...node.properties.action, mappings } }
  const clipboard = parseClipboardData(
    JSON.stringify({
      modelType: model,
      nodes: [{ ...node, properties }],
      connections: [],
      messages: [],
      timestamp: 0,
    })
  )
  if (!clipboard) throw new Error('Expected a parseable clipboard draft')
  Object.assign(node, { properties: clipboard.nodes[0].properties })
  return flow
}

function generateDefinition(flow: ReturnType<typeof definition>): string {
  return flow.type === 'TBBPM' ? generateTbbpmXml(flow) : generateBpmnXml(flow)
}

describe.each(['TBBPM', 'BPMN'] as const)('%s mapping direction drafts', (model) => {
  it.each([{ source: 'invalid' }, { metadata: 'effectId' }, { unknown: 'extra' }])(
    'rejects unsupported action output fields before export: %j',
    (patch) => {
      const flow = definitionWithClipboardMappings(model, false, [
        { direction: 'output', target: 'request', dataType: 'java.lang.String', ...patch },
      ])
      const before = structuredClone(flow)
      expect(() => generateDefinition(flow)).toThrow('unsupported properties')
      const result = validateDesignerProcess(flow)
      expect(result.valid).toBe(false)
      expect(result.issues).toContainEqual(
        expect.objectContaining({
          code: 'mapping.unsupportedFields',
          nodeIds: ['task'],
        })
      )
      expect(flow).toEqual(before)
    }
  )
  describe.each([false, true])('process call: %s', (processCall) => {
    const typed = processCall ? {} : { dataType: 'java.lang.String' }
    const invalidDirection = { direction: 'sideways', target: 'value', source: 'request', ...typed }

    it('reports an invalid clipboard direction before XML export without changing the draft', () => {
      const flow = definitionWithClipboardMappings(model, processCall, [invalidDirection])
      const before = structuredClone(flow)
      const result = validateDesignerProcess(flow)

      expect(result.valid).toBe(false)
      expect(result.issues).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            code: `${model.toLowerCase()}.mapping.incomplete`,
            nodeIds: ['task'],
          }),
        ])
      )
      expect(() => generateDefinition(flow)).toThrow('Mapping direction must be input or output')
      expect(flow).toEqual(before)
    })

    it.each(['input', 'output'] as const)(
      'preserves a valid %s clipboard direction',
      (direction) => {
        const mapping =
          direction === 'input'
            ? { direction, target: 'value', source: 'request', ...typed }
            : {
                direction,
                target: 'request',
                ...(processCall ? { source: 'result' } : {}),
                ...typed,
              }
        const flow = definitionWithClipboardMappings(model, processCall, [mapping])
        const before = structuredClone(flow)

        expect(validateDesignerProcess(flow)).toMatchObject({ valid: true, issues: [] })
        expect(() => generateDefinition(flow)).not.toThrow()
        expect(flow).toEqual(before)
      }
    )

    it('keeps diagnostics for later mappings after an invalid direction', () => {
      const input = { direction: 'input', target: 'value', source: 'request', value: '', ...typed }
      const output = {
        direction: 'output',
        target: 'missing',
        ...(processCall ? { source: 'result' } : {}),
        ...typed,
      }
      const flow = definitionWithClipboardMappings(model, processCall, [
        invalidDirection,
        input,
        { ...input },
        output,
        { ...output },
      ])
      const before = structuredClone(flow)
      const result = validateDesignerProcess(flow)
      const codes = result.issues.map((issue) => issue.code)
      const prefix = model.toLowerCase()

      expect(result.valid).toBe(false)
      expect(codes).toEqual(
        expect.arrayContaining([
          `${prefix}.mapping.incomplete`,
          `${prefix}.mapping.duplicate`,
          'mapping.inapplicableValue',
          `${prefix}.mapping.unknownOutputTarget`,
          `${prefix}.mapping.duplicateOutputTarget`,
          ...(!processCall ? [`${prefix}.mapping.multipleOutputs`] : []),
        ])
      )
      expect(
        result.issues
          .filter((issue) => issue.code === 'mapping.inapplicableValue')
          .map((issue) => issue.params?.reason)
      ).toEqual(['source', 'source'])
      expect(flow).toEqual(before)
    })
  })
})
