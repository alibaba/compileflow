import { toError } from '@/shared/errors'
import {
  type InvocationPolicy,
  validateInvocationPolicy,
} from '@/shared/processes/types/invocationPolicy'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'
import { visibleActionVariableTypes } from '@/shared/processes/types/visibleActionVariables'

import { actionFindings } from '../actionValidation'
import {
  BaseNodeValidator,
  type ValidationContext,
  type ValidationIssue,
} from '../NodeValidationStrategy'

export class AutoTaskNodeValidator extends BaseNodeValidator {
  validate(node: TbbpmNode, ctx: ValidationContext): ValidationIssue[] {
    const action = node.properties.action
    const visibleVariables =
      action?.effectPolicy?.recoveryPlanVariable !== undefined
        ? visibleActionVariableTypes(node, ctx.nodeById, ctx.processVariables)
        : undefined

    const issues = actionFindings(action, visibleVariables).map((finding) =>
      this.issue(node.id, finding.code, 'error', 'property', finding.params)
    )
    if (node.type === 'autoTask' && action?.actionType === 'script') {
      issues.push(
        this.issue(node.id, 'autoTask.unsupportedActionType', 'error', 'compileflow', {
          actionType: action.actionType,
        })
      )
    }
    issues.push(...this.validateInvocationPolicy(node, action?.invocationPolicy))
    return issues
  }

  private validateInvocationPolicy(
    node: TbbpmNode,
    policy: InvocationPolicy | undefined
  ): ValidationIssue[] {
    if (policy === undefined) return []
    const issues: ValidationIssue[] = []
    try {
      validateInvocationPolicy(policy)
    } catch (error) {
      issues.push(
        this.issue(node.id, 'invocationPolicy.invalid', 'error', 'property', {
          message: toError(error).message,
        })
      )
    }
    return issues
  }
}
