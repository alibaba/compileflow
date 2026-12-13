import { describe, expect, it } from 'vitest'

import { mappingFindings } from '@/authoring/designer/validation/mappingValidation'

import type { ActionDefinition } from '../../types/action'
import { BPMN_ACTION_XML, generateActionElementXml, parseActionElement } from '../actionXml'

describe('action XML mapping identity', () => {
  it('preserves duplicate input targets in drafts and reports them through validation', () => {
    const action: ActionDefinition = {
      actionType: 'class',
      className: 'example.Task',
      method: 'run',
      mappings: [
        {
          direction: 'input',
          target: 'argument',
          dataType: 'java.lang.String',
          source: 'first',
        },
        {
          direction: 'input',
          target: 'argument',
          dataType: 'java.lang.String',
          source: 'second',
        },
      ],
    }
    const xml = generateActionElementXml(action, '', '  ', BPMN_ACTION_XML)
    const document = new DOMParser().parseFromString(
      `<root xmlns:cf="http://www.compileflow.org">${xml}</root>`,
      'text/xml'
    )
    const restored = parseActionElement(
      document.documentElement.firstElementChild!,
      BPMN_ACTION_XML
    )
    expect(restored.mappings).toEqual(action.mappings)
    expect(
      mappingFindings({
        dialect: 'bpmn',
        mappings: restored.mappings,
        processCall: false,
        singleOutput: true,
        outputDataTypeRequired: false,
        processVariableNames: new Set(),
      }).map((finding) => finding.code)
    ).toContain('bpmn.mapping.duplicate')
  })
})

describe('explicit Effect metadata', () => {
  it.each([undefined, BPMN_ACTION_XML])(
    'round-trips metadata as a distinct input source',
    (dialect) => {
      const action: ActionDefinition = {
        actionType: 'class',
        className: 'example.Task',
        method: 'run',
        execution: 'effect',
        mappings: [
          {
            direction: 'input',
            target: 'effectId',
            dataType: 'java.lang.String',
            metadata: 'effectId',
          },
        ],
      }
      const xml = generateActionElementXml(action, '', '  ', dialect)
      expect(xml).toContain('metadata="effectId"')
      expect(xml).not.toContain('source=')
      const document = new DOMParser().parseFromString(
        '<root xmlns:cf="http://www.compileflow.org">' + xml + '</root>',
        'text/xml'
      )
      expect(
        parseActionElement(document.documentElement.firstElementChild!, dialect).mappings
      ).toEqual(action.mappings)
    }
  )
})
