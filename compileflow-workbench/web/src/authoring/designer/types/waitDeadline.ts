import { findDirectJavaMutation } from '../validation/javaConditionExpression'

import { parseProtocolDuration } from './protocolDuration'
import { isValidProtocolInstant } from './protocolInstant'

export const WAIT_DEADLINE_PROPERTIES = [
  'timeout',
  'timeoutExpression',
  'deadlineAt',
  'deadlineAtExpression',
] as const
export type WaitDeadlineProperty = (typeof WAIT_DEADLINE_PROPERTIES)[number]
export type WaitDeadline = Partial<Record<WaitDeadlineProperty, string>>

/** Authoring validation; the Store remains the authority for expiry. */
export function validateWaitDeadline(value: WaitDeadline): void {
  const declared = WAIT_DEADLINE_PROPERTIES.filter((key) => value[key] !== undefined)
  if (declared.length > 1) {
    throw new Error(
      'Wait accepts at most one timeout, timeoutExpression, deadlineAt, or deadlineAtExpression'
    )
  }
  if (value.timeout !== undefined) {
    parseProtocolDuration(value.timeout, 'timeout', { maximumMilliseconds: 3_153_600_000_000n })
  }
  if (value.timeoutExpression !== undefined && !value.timeoutExpression.trim()) {
    throw new Error('timeoutExpression must not be blank')
  }
  if (value.deadlineAtExpression !== undefined && !value.deadlineAtExpression.trim()) {
    throw new Error('deadlineAtExpression must not be blank')
  }
  for (const property of ['timeoutExpression', 'deadlineAtExpression'] as const) {
    const mutation = findDirectJavaMutation(value[property])
    if (mutation) {
      throw new Error(property + ' must be read-only; detected direct mutation ' + mutation)
    }
  }
  if (
    value.deadlineAt !== undefined &&
    !isValidProtocolInstant(value.deadlineAt, { wholeMilliseconds: true })
  ) {
    throw new Error('deadlineAt must be an ISO-8601 instant with whole-millisecond precision')
  }
}
