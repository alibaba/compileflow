import { findBuiltInExample } from '@/shared/api/builtInExamples'
import type { Example } from '@/shared/contracts'

const defaultResults = new Map<string, Record<string, string | number>>([
  ['learn.bpmn.branch-selection', {}],
  ['learn.tbbpm.greeting', { message: 'Hello, World' }],
  ['learn.bpmn.routing', { route: 'manual-review' }],
  ['learn.tbbpm.parallel', { leftResult: 20, rightResult: 22 }],
  ['learn.bpmn.script-task', { status: 'completed' }],
])

export function exampleXmlFilename(example: Example): string {
  return `${example.id}.${example.modelType === 'TBBPM' ? 'bpm' : 'bpmn'}`
}

export interface LocalJavaGuide {
  check: string
  run: string
  expected: string
  mappedScript: boolean
}

/** Only the bundled XML has known commands and expected return values. */
export function localJavaGuide(example: Example): LocalJavaGuide | undefined {
  const original = findBuiltInExample(example.id)
  const result = defaultResults.get(example.id)
  if (
    !original ||
    !result ||
    original.modelType !== example.modelType ||
    original.code !== example.code
  ) {
    return undefined
  }

  const args = `${original.modelType} ${original.id} "$HOME/Downloads/${exampleXmlFilename(original)}"`
  return {
    check: `./cf check ${args}`,
    run: `./cf run ${args}`,
    expected: JSON.stringify(result),
    mappedScript: original.id !== 'learn.bpmn.branch-selection',
  }
}
