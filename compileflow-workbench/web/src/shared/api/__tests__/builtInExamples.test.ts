import { describe, expect, it } from 'vitest'

import {
  createSimulationEngine,
  ExecutionState,
} from '@/authoring/designer/simulation/ProcessSimulationEngine'
import { validateDesignerProcess } from '@/authoring/designer/validation/designerProcessValidation'
import { LEARN_CATEGORIES } from '@/shared/constants'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { listBuiltInExamples } from '../builtInExamples'

describe('example catalog', () => {
  it('uses stable category identifiers understood by filters and routes', () => {
    const supportedCategories = new Set(Object.values(LEARN_CATEGORIES))

    for (const example of listBuiltInExamples()) {
      expect(supportedCategories.has(example.category), example.id).toBe(true)
    }
  })

  it.each([
    [150, 'highValue'],
    [50, 'standardValue'],
  ] as const)('simulates branch selection for amount %i', async (amount, edge) => {
    const example = listBuiltInExamples().find((item) => item.id === 'learn.bpmn.branch-selection')!
    const parsed = parseBpmnXml(example.code)
    expect(parsed.success, parsed.error?.message).toBe(true)
    const result = await createSimulationEngine(parsed.data!).start({ amount })
    expect(result.state).toBe(ExecutionState.COMPLETED)
    expect(result.context.path).toEqual(['start', 'decision', 'end'])
    expect(
      result.events
        .filter((event) => event.type === 'edge-traverse')
        .map((event) => event.connectionId)
    ).toEqual(['toDecision', edge])
  })

  it.each([
    ['learn.tbbpm.greeting', {}, { message: 'Hello, World' }],
    ['learn.tbbpm.greeting', { name: 'Ada' }, { message: 'Hello, Ada' }],
    ['learn.bpmn.routing', {}, { route: 'manual-review' }],
    ['learn.bpmn.routing', { amount: 50 }, { route: 'automatic' }],
    ['learn.bpmn.script-task', {}, { status: 'completed' }],
  ] as const)('previews the actual %s mappings with %j', async (id, input, expected) => {
    const example = listBuiltInExamples().find((item) => item.id === id)!
    const parsed =
      example.modelType === 'BPMN' ? parseBpmnXml(example.code) : parseTbbpmXml(example.code)
    expect(parsed.success, parsed.error?.message).toBe(true)
    const result = await createSimulationEngine(parsed.data!).start(input)
    expect(result.state, result.error).toBe(ExecutionState.COMPLETED)
    expect(result.finalVariables).toMatchObject(expected)
  })

  it('contains protocol-valid, designer-valid executable models', () => {
    for (const example of listBuiltInExamples()) {
      const parsed =
        example.modelType === 'BPMN'
          ? parseBpmnXml(example.code)
          : parseTbbpmXml(example.code, { validate: true, schemaValidate: true })

      expect(parsed.success, `${example.id}: ${parsed.error?.message}`).toBe(true)
      expect(parsed.data?.code, example.id).toBe(example.id)

      const validation = validateDesignerProcess(parsed.data!)
      expect(
        validation.issues.filter((issue) => issue.level === 'error'),
        example.id
      ).toEqual([])
    }
  })
})
