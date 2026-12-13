import { expect, test } from 'vitest'

import { validateOutcomeVariable, WAIT_OUTCOME_TYPE } from '../waitTargets'

test('allows ordinary outcome declarations without direction or default restrictions', () => {
  for (const inOutType of ['param', 'inner', 'return']) {
    const variables = new Map([
      ['outcome', { type: WAIT_OUTCOME_TYPE, inOutType, defaultValue: 'null' }],
    ])
    expect(() => validateOutcomeVariable('outcome', variables)).not.toThrow()
  }
})

test.each(['missing', 'text', 'shortType', '', 'outcome.value'])(
  'rejects invalid outcome target %s',
  (target) => {
    const variables = new Map([
      ['outcome', { type: WAIT_OUTCOME_TYPE }],
      ['text', { type: 'java.lang.String' }],
      ['shortType', { type: 'WaitOutcome' }],
    ])
    expect(() => validateOutcomeVariable(target, variables)).toThrow()
  }
)

test('keeps an omitted outcome target optional', () => {
  expect(() => validateOutcomeVariable(undefined, new Map())).not.toThrow()
})
