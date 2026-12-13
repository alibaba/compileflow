import { describe, expect, it } from 'vitest'

import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import type { BpmnNode, BpmnProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { parseClipboardData } from '../hooks/clipboardData'

function clipboardProcess(properties: Record<string, unknown>): BpmnProcessDefinition {
  const clipboard = parseClipboardData(
    JSON.stringify({
      modelType: 'BPMN',
      nodes: [{ id: 'task', type: 'bpmn:ScriptTask', position: { x: 0, y: 0 }, properties }],
      connections: [],
      messages: [],
      timestamp: Date.now(),
    })
  )
  expect(clipboard).not.toBeNull()
  return {
    id: 'draft',
    code: 'draft',
    name: 'Draft',
    type: 'BPMN',
    nodes: clipboard!.nodes as BpmnNode[],
    connections: [],
  }
}

describe('BPMN clipboard property representation', () => {
  it.each(['replayable" name="changed', 'effect" name="changed'])(
    'rejects execution %j instead of adding XML attributes',
    (execution) => {
      expect(() =>
        generateProcessXml(
          clipboardProcess({
            scriptFormat: 'java',
            script: 'value = 1;',
            execution,
          })
        )
      ).toThrow()
    }
  )

  it.each(['true', 'false', 1, 0, null, 'true" id="changed'])(
    'rejects non-boolean multi-instance flags: %j',
    (isSequential) => {
      expect(() =>
        generateProcessXml(
          clipboardProcess({
            loopCharacteristics: { type: 'multiInstance', isSequential, collection: '', item: '' },
          })
        )
      ).toThrow()
    }
  )

  it.each(['true', 'false', 1, 0, null, 'true" id="changed'])(
    'rejects non-boolean standard-loop flags: %j',
    (testBefore) => {
      expect(() =>
        generateProcessXml(
          clipboardProcess({
            loopCharacteristics: { type: 'standard', testBefore, loopMaximum: 1 },
          })
        )
      ).toThrow()
    }
  )
})
