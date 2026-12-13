import type { TbbpmNode, TbbpmNodeType } from '@/shared/processes/types/tbbpm'

import type {
  NodeValidationStrategy,
  ValidationContext,
  ValidationIssue,
} from './NodeValidationStrategy'
import {
  AutoTaskNodeValidator,
  BreakContinueNodeValidator,
  ExclusiveNodeValidator,
  EndNodeValidator,
  GatewayNodeValidator,
  LoopNodeValidator,
  ScriptTaskNodeValidator,
  StartNodeValidator,
  BpmCallNodeValidator,
  TimerTaskNodeValidator,
  WaitTaskNodeValidator,
} from './strategies'

// These node types have no additional property rules; shared validation still applies.
const NO_PROPERTY_RULES: NodeValidationStrategy = { validate: () => [] }

// All strategies are stateless; each validation receives its own process context.
const TBBPM_NODE_VALIDATORS: Readonly<Record<TbbpmNodeType, NodeValidationStrategy>> = {
  start: new StartNodeValidator(),
  end: new EndNodeValidator(),
  autoTask: new AutoTaskNodeValidator(),
  scriptTask: new ScriptTaskNodeValidator(),
  exclusive: new ExclusiveNodeValidator(),
  subBpm: NO_PROPERTY_RULES,
  bpmCall: new BpmCallNodeValidator(),
  while: new LoopNodeValidator(),
  foreach: new LoopNodeValidator(),
  waitTask: new WaitTaskNodeValidator(),
  timerTask: new TimerTaskNodeValidator(),
  parallel: new GatewayNodeValidator(),
  inclusive: new GatewayNodeValidator(),
  break: new BreakContinueNodeValidator(),
  continue: new BreakContinueNodeValidator(),
  note: NO_PROPERTY_RULES,
}

export function validateTbbpmNode(node: TbbpmNode, context: ValidationContext): ValidationIssue[] {
  return TBBPM_NODE_VALIDATORS[node.type].validate(node, context)
}
