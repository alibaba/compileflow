import { isExactIdentity } from '@/shared/processes/types/exactIdentity'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'
import { validateWaitDeadline } from '@/shared/processes/types/waitDeadline'
import {
  validateOutcomeVariable,
  validateWaitResolvedAtVariable,
  validateWaitOutputs,
} from '@/shared/processes/types/waitTargets'

import { BaseNodeValidator, type ValidationContext } from '../NodeValidationStrategy'

export class WaitTaskNodeValidator extends BaseNodeValidator {
  validate(node: TbbpmNode, ctx: ValidationContext) {
    const issues = []
    const event = node.properties.event
    if (event !== undefined && (typeof event !== 'string' || !isExactIdentity(event, 512))) {
      issues.push(this.issue(node.id, 'wait.event.invalid', 'error', 'property'))
    }
    try {
      validateWaitDeadline(node.properties)
    } catch {
      issues.push(this.issue(node.id, 'wait.deadline.invalid', 'error', 'property'))
    }
    try {
      validateOutcomeVariable(node.properties.outcomeVariable, ctx.processVariables)
    } catch {
      issues.push(this.issue(node.id, 'wait.outcome.invalid', 'error', 'property'))
    }
    try {
      validateWaitResolvedAtVariable(node.properties.resolvedAtVariable, ctx.processVariables)
    } catch {
      issues.push(this.issue(node.id, 'wait.resolvedAt.invalid', 'error', 'property'))
    }
    try {
      validateWaitOutputs(node.properties, ctx.processVariables)
    } catch {
      issues.push(this.issue(node.id, 'wait.outputs.invalid', 'error', 'property'))
    }
    return issues
  }
}
