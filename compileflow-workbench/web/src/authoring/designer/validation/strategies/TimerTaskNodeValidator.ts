import { parseProtocolDuration } from '@/shared/processes/types/protocolDuration'
import { isValidProtocolInstant } from '@/shared/processes/types/protocolInstant'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'
import { findDirectJavaMutation } from '@/shared/processes/validation/javaConditionExpression'

import { BaseNodeValidator, type ValidationContext } from '../NodeValidationStrategy'

export class TimerTaskNodeValidator extends BaseNodeValidator {
  validate(node: TbbpmNode, _ctx: ValidationContext) {
    void _ctx
    const schedules = [
      node.properties.duration,
      node.properties.durationExpression,
      node.properties.wakeAt,
      node.properties.wakeAtExpression,
    ].filter((value) => value !== undefined)
    if (schedules.length !== 1 || typeof schedules[0] !== 'string' || !schedules[0].trim()) {
      return [this.issue(node.id, 'timerTask.schedule', 'error', 'property')]
    }
    if (node.properties.duration !== undefined) {
      try {
        parseProtocolDuration(node.properties.duration, 'Timer duration')
      } catch {
        return [this.issue(node.id, 'timerTask.duration', 'error', 'property')]
      }
    }
    if (node.properties.wakeAt !== undefined && !isValidProtocolInstant(node.properties.wakeAt)) {
      return [this.issue(node.id, 'timerTask.wakeAt', 'error', 'property')]
    }
    const mutation = findDirectJavaMutation(
      node.properties.durationExpression ?? node.properties.wakeAtExpression
    )
    if (mutation) {
      return [
        this.issue(node.id, 'condition.directMutation', 'error', 'property', {
          operator: mutation,
        }),
      ]
    }
    return []
  }
}
