import { fireEvent, screen } from '@testing-library/react'
import { describe, expect, test, vi } from 'vitest'

import type { BpmnNode } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { BpmnValidator } from '../../../validation/BpmnValidator'
import ScriptTaskPropertiesTab from '../ScriptTaskPropertiesTab'

vi.mock('@/app/hooks', () => ({ useAppSelector: () => ({ nodes: [], variables: [] }) }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('../ScriptSourceEditor', () => ({ ScriptSourceEditor: () => null }))

const languageCases = [
  { label: 'omitted', language: {} },
  { label: 'explicitly empty', language: { scriptFormat: '' } },
  { label: 'valid qlexpress', language: { scriptFormat: 'qlexpress' } },
]

const policyEdits = [
  {
    field: 'invocationPolicy',
    execution: 'replayable',
    switchLabel: 'designer.props.common.invocationPolicyEnabled',
    expectedPolicy: {},
  },
  {
    field: 'effectPolicy',
    execution: 'effect',
    switchLabel: 'designer.props.common.effectPolicyEnabled',
    expectedPolicy: { recovery: 'manual' },
  },
] as const

function hasMissingLanguage(node: BpmnNode) {
  return new BpmnValidator([node], [])
    .validateNodeRules()
    .some((error) => error.code === 'bpmn.scriptTask.missingScriptFormat')
}

describe.each(policyEdits)('$field-only updates', (policy) => {
  test.each(languageCases)(
    'preserves $label script language and unrelated draft fields',
    ({ language }) => {
      const properties: BpmnNode['properties'] = {
        ...language,
        script: ' \n answer = 1;\n ',
        execution: policy.execution,
        mappings: [
          { direction: 'input', source: 'input', target: 'value', dataType: 'java.lang.String' },
        ],
        invocationPolicy: undefined,
        effectPolicy: undefined,
        loopCharacteristics: {
          type: 'standard',
          testBefore: true,
          loopCondition: 'false',
          loopMaximum: 3,
        },
      }
      const node: BpmnNode = {
        id: 'script',
        type: 'bpmn:ScriptTask',
        name: 'Draft script',
        position: { x: 0, y: 0 },
        properties,
      }
      const missingLanguage = !properties.scriptFormat
      expect(hasMissingLanguage(node)).toBe(missingLanguage)

      const onUpdate = vi.fn<(nodeId: string, properties: Record<string, unknown>) => void>()
      const view = renderWithAntd(<ScriptTaskPropertiesTab node={node} onUpdate={onUpdate} />)
      const policySwitch = screen.getByRole('switch', { name: policy.switchLabel })
      expect(policySwitch).not.toBeChecked()
      expect(onUpdate).not.toHaveBeenCalled()

      fireEvent.click(policySwitch)

      expect(onUpdate).toHaveBeenCalledTimes(1)
      const [updatedId, patch] = onUpdate.mock.calls[0]!
      expect(updatedId).toBe(node.id)
      expect(patch).not.toHaveProperty('loopCharacteristics')
      const updatedProperties = { ...properties, ...patch }
      expect(updatedProperties).toStrictEqual({
        ...properties,
        scriptFormat: properties.scriptFormat,
        [policy.field]: policy.expectedPolicy,
      })
      expect(updatedProperties.scriptFormat).toBe(properties.scriptFormat)
      expect(updatedProperties.script).toBe(properties.script)
      expect(updatedProperties.mappings).toBe(properties.mappings)
      expect(updatedProperties.loopCharacteristics).toBe(properties.loopCharacteristics)
      expect(properties[policy.field]).toBeUndefined()

      const updatedNode: BpmnNode = { ...node, properties: updatedProperties }
      expect(hasMissingLanguage(updatedNode)).toBe(missingLanguage)
      view.rerender(<ScriptTaskPropertiesTab node={updatedNode} onUpdate={onUpdate} />)
      expect(screen.getByRole('switch', { name: policy.switchLabel })).toBeChecked()
      expect(onUpdate).toHaveBeenCalledTimes(1)
    }
  )
})
