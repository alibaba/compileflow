import { createInstance } from 'i18next'
import { describe, expect, it } from 'vitest'

import enAuthoring from '@/shared/i18n/en/authoring'
import zhAuthoring from '@/shared/i18n/zh/authoring'
import { generateBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type {
  ProcessVariable,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'

import { validateDesignerProcess } from '../designerProcessValidation'
import { translateValidationIssue } from '../topologyValidationI18n'

function flow(type: 'BPMN' | 'TBBPM', variable: ProcessVariable): UnifiedProcessDefinition {
  const common = {
    id: 'variable.identity',
    code: 'variable.identity',
    name: 'Variable identity',
    connections: [{ id: 'to-end', sourceId: 'start', targetId: 'end' }],
    variables: [variable],
  }
  return type === 'BPMN'
    ? {
        ...common,
        type,
        nodes: [
          { id: 'start', type: 'bpmn:StartEvent', position: { x: 0, y: 0 }, properties: {} },
          { id: 'end', type: 'bpmn:EndEvent', position: { x: 100, y: 0 }, properties: {} },
        ],
      }
    : {
        ...common,
        type,
        nodes: [
          { id: 'start', type: 'start', position: { x: 0, y: 0 }, properties: {} },
          { id: 'end', type: 'end', position: { x: 100, y: 0 }, properties: {} },
        ],
      }
}

function exportXml(definition: UnifiedProcessDefinition): string {
  return definition.type === 'BPMN' ? generateBpmnXml(definition) : generateTbbpmXml(definition)
}

describe.each(['BPMN', 'TBBPM'] as const)('%s process variable identity', (type) => {
  it.each([
    ['name', ' value', 'process.variable.invalidName'],
    ['name', 'value ', 'process.variable.invalidName'],
    ['type', ' java.lang.String', 'process.variable.invalidType'],
    ['type', 'java.lang.String ', 'process.variable.invalidType'],
  ] as const)('rejects surrounding whitespace in %s: %j before export', (field, value, code) => {
    const variable: ProcessVariable = {
      name: 'value',
      type: 'java.lang.String',
      inOutType: 'param',
    }
    variable[field] = value
    const definition = flow(type, variable)
    const authored = structuredClone(definition)

    expect(() => exportXml(definition)).toThrow(/surrounding whitespace/)
    const result = validateDesignerProcess(definition)

    expect(result.valid).toBe(false)
    expect(result.issues).toEqual(expect.arrayContaining([expect.objectContaining({ code })]))
    expect(definition).toEqual(authored)
  })

  it('preserves meaningful internal whitespace in a Java generic type', () => {
    const variable: ProcessVariable = {
      name: 'value',
      type: 'java.util.Map<java.lang.String, java.lang.Integer>',
      inOutType: 'param',
    }
    const definition = flow(type, variable)

    expect(validateDesignerProcess(definition)).toMatchObject({ valid: true, issues: [] })
    expect(() => exportXml(definition)).not.toThrow()
    expect(definition.variables?.[0].type).toBe(variable.type)
  })
})

it.each([
  ['en', enAuthoring],
  ['zh', zhAuthoring],
] as const)('explains the variable type error in %s', async (language, catalog) => {
  const i18n = createInstance()
  await i18n.init({
    lng: language,
    fallbackLng: false,
    keySeparator: false,
    resources: { [language]: { translation: catalog } },
  })
  const definition = flow('TBBPM', {
    name: 'value',
    type: ' java.lang.String',
    inOutType: 'param',
  })
  const result = validateDesignerProcess(definition)
  expect(result.issues).toHaveLength(1)
  const rendered = translateValidationIssue(result.issues[0], i18n.t.bind(i18n)).message
  expect(rendered).not.toContain('designer.validation.')
  expect(rendered).toContain('value')
  expect(rendered).toBe(
    i18n.t('designer.validation.property.process.variable.invalidType', { name: 'value' })
  )
})
