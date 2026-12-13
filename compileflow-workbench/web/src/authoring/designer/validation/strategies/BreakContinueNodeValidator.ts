import type { TbbpmNode } from '@/shared/processes/types/tbbpm'
import { findDirectJavaMutation } from '@/shared/processes/validation/javaConditionExpression'

import {
  BaseNodeValidator,
  type ValidationContext,
  type ValidationIssue,
} from '../NodeValidationStrategy'

/** Rejects mutating expressions on break and continue nodes. */
export class BreakContinueNodeValidator extends BaseNodeValidator {
  validate(node: TbbpmNode, ctx: ValidationContext): ValidationIssue[] {
    void ctx
    const condition = node.properties.condition
    if (condition !== undefined && typeof condition !== 'string') {
      return [this.issue(node.id, 'condition.invalidType', 'error', 'property')]
    }
    const mutation = findDirectJavaMutation(condition)
    return mutation
      ? [
          this.issue(node.id, 'condition.directMutation', 'error', 'property', {
            operator: mutation,
          }),
        ]
      : []
  }
}
