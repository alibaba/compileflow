import { describe, expect, test } from 'vitest'

import { validateDesignerProcess } from '@/authoring/designer/validation/designerProcessValidation'

import type { ProcessVariable } from '../../types/flowDefinition'
import { generateBpmnXml, parseBpmnXml } from '../bpmnXmlCodec'
import { generateTbbpmXml, parseTbbpmXml } from '../tbbpmXmlCodec'

function draft(variable: ProcessVariable) {
  return {
    id: 'variable-contract',
    code: 'variable-contract',
    name: 'Variable contract',
    nodes: [],
    connections: [],
    variables: [variable],
  }
}

describe('process-variable serialization contract', () => {
  test.each(['TBBPM', 'BPMN'] as const)(
    'preserves XML attribute whitespace for %s defaults',
    (type) => {
      const variable: ProcessVariable = {
        name: 'message',
        type: 'java.lang.String',
        inOutType: 'param',
        defaultValue: 'first\nsecond\tthird\rfourth',
      }
      const result =
        type === 'TBBPM'
          ? parseTbbpmXml(generateTbbpmXml({ ...draft(variable), type }))
          : parseBpmnXml(generateBpmnXml({ ...draft(variable), type }))

      expect(result.success).toBe(true)
      expect(result.data?.variables?.[0].defaultValue).toBe(variable.defaultValue)
    }
  )

  test.each([
    ['TBBPM', '\u2160total'],
    ['BPMN', '\u2160total'],
    ['TBBPM', '\u{10140}total'],
    ['BPMN', '\u{10140}total'],
  ] as const)('imports, validates, and round-trips %s letter-number variable %s', (type, name) => {
    const xml =
      type === 'TBBPM'
        ? `<bpm code="letter.number">
              <var name="${name}" dataType="int" defaultValue="42" inOutType="return"/>
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>`
        : `<bpmn:definitions
                xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                xmlns:cf="http://www.compileflow.org"
                targetNamespace="urn:compileflow:test">
              <bpmn:process id="letter.number" isExecutable="true">
                <bpmn:extensionElements>
                  <cf:var name="${name}" dataType="int" defaultValue="42" inOutType="return"/>
                </bpmn:extensionElements>
                <bpmn:startEvent id="start"/>
                <bpmn:sequenceFlow id="to-end" sourceRef="start" targetRef="end"/>
                <bpmn:endEvent id="end"/>
              </bpmn:process>
            </bpmn:definitions>`
    const parsed = type === 'TBBPM' ? parseTbbpmXml(xml) : parseBpmnXml(xml)

    expect(parsed.success).toBe(true)
    if (!parsed.success || !parsed.data) throw new Error('Expected a valid process')
    expect(parsed.data.variables?.[0].name).toBe(name)
    expect(validateDesignerProcess(parsed.data).issues).toEqual([])

    const reparsed =
      parsed.data.type === 'TBBPM'
        ? parseTbbpmXml(generateTbbpmXml(parsed.data))
        : parseBpmnXml(generateBpmnXml(parsed.data))
    expect(reparsed.success).toBe(true)
    expect(reparsed.data?.variables?.[0].name).toBe(name)
  })

  test('rejects invalid Java names when importing either model format', () => {
    const tbbpm = parseTbbpmXml(
      '<bpm code="invalid"><var name="order-id" dataType="java.lang.String" inOutType="param"/></bpm>'
    )
    const bpmn = parseBpmnXml(`<?xml version="1.0" encoding="UTF-8"?>
      <bpmn:definitions
          xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
          xmlns:cf="http://www.compileflow.org"
          id="definitions"
          targetNamespace="urn:compileflow:test">
        <bpmn:process id="invalid" isExecutable="true">
          <bpmn:extensionElements>
            <cf:var name="order-id" dataType="java.lang.String" inOutType="param"/>
          </bpmn:extensionElements>
        </bpmn:process>
      </bpmn:definitions>`)

    expect(tbbpm.success).toBe(false)
    expect(tbbpm.error?.message).toContain('valid Java identifier')
    expect(bpmn.success).toBe(false)
    expect(bpmn.error?.message).toContain('valid Java identifier')
  })

  test.each(['_cf$state', '__cf_metadata'])(
    'rejects the reserved namespace %s when exporting either model format',
    (name) => {
      const reservedVariable: ProcessVariable = {
        name,
        type: 'java.lang.String',
        inOutType: 'inner',
      }

      expect(() => generateTbbpmXml({ ...draft(reservedVariable), type: 'TBBPM' })).toThrow(
        'reserved CompileFlow identifier prefix'
      )
      expect(() => generateBpmnXml({ ...draft(reservedVariable), type: 'BPMN' })).toThrow(
        'reserved CompileFlow identifier prefix'
      )
    }
  )

  test('rejects surrounding whitespace in TBBPM variable data types', () => {
    const parsed = parseTbbpmXml(
      '<bpm code="invalid"><var name="order" dataType=" java.lang.String " inOutType="param"/></bpm>'
    )
    const variable: ProcessVariable = {
      name: 'order',
      type: ' java.lang.String ',
      inOutType: 'param',
    }

    expect(parsed.success).toBe(false)
    expect(parsed.error?.message).toContain('dataType must not contain surrounding whitespace')
    expect(() => generateTbbpmXml({ ...draft(variable), type: 'TBBPM' })).toThrow(
      'dataType must not contain surrounding whitespace'
    )
  })
})
