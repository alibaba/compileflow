import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import type { ValidationContext, ValidationIssue } from '../NodeValidationStrategy'

import { AutoTaskNodeValidator } from './AutoTaskNodeValidator'

export class ScriptTaskNodeValidator extends AutoTaskNodeValidator {
  override validate(node: TbbpmNode, ctx: ValidationContext): ValidationIssue[] {
    const issues = super.validate(node, ctx)
    const rawActionType: unknown = node.properties.action?.actionType
    const actionType = typeof rawActionType === 'string' ? rawActionType.trim() : ''
    if (actionType !== 'script') {
      issues.push(
        this.issue(node.id, 'scriptTask.unsupportedActionType', 'error', 'compileflow', {
          actionType,
        })
      )
    }
    return issues
  }
}
