import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { isTerminalScopeExit } from '../connectionIndex'
import { BaseNodeValidator, type ValidationContext } from '../NodeValidationStrategy'

export class EndNodeValidator extends BaseNodeValidator {
  validate(node: TbbpmNode, ctx: ValidationContext) {
    const issues = []
    const hasAbruptIncoming = ctx.nodes.some(
      (candidate) =>
        candidate.parentId === node.parentId &&
        isTerminalScopeExit(candidate, this.outgoing(candidate.id, ctx).length)
    )
    if (this.incoming(node.id, ctx).length === 0 && !hasAbruptIncoming) {
      issues.push(this.issue(node.id, 'end.mustHaveIncoming'))
    }
    if (this.outgoing(node.id, ctx).length > 0) {
      issues.push(this.issue(node.id, 'end.shouldNotHaveOutgoing', 'error'))
    }
    return issues
  }
}
