export const SIM_ERROR_NO_START = 'SIM_NO_START'
export const SIM_ERROR_MULTIPLE_STARTS = 'SIM_ERROR_MULTIPLE_STARTS'
export const SIM_ERROR_ROUTING_UNSUPPORTED = 'SIM_ERROR_ROUTING_UNSUPPORTED'
export const SIM_ERROR_SERVICE_SEMANTICS_UNSUPPORTED = 'SIM_ERROR_SERVICE_SEMANTICS_UNSUPPORTED'
export const SIM_ERROR_SCRIPT_UNSUPPORTED = 'SIM_ERROR_SCRIPT_UNSUPPORTED'
export const SIM_ERROR_SCRIPT_INPUT = 'SIM_ERROR_SCRIPT_INPUT'
export const SIM_ERROR_SCRIPT_OUTPUT = 'SIM_ERROR_SCRIPT_OUTPUT'
export const SIM_ERROR_SCRIPT_EXPRESSION = 'SIM_ERROR_SCRIPT_EXPRESSION'
export const SIM_ERROR_VARIABLE_INPUT = 'SIM_ERROR_VARIABLE_INPUT'
export const SIM_ERROR_VARIABLE_TYPE = 'SIM_ERROR_VARIABLE_TYPE'
export const SIM_ERROR_VARIABLE_DEFAULT = 'SIM_ERROR_VARIABLE_DEFAULT'
export const SIM_ERROR_STEP_NOT_PAUSED = 'SIM_STEP_NOT_PAUSED'
export const SIM_ERROR_CONTINUE_NOT_PAUSED = 'SIM_ERROR_CONTINUE_NOT_PAUSED'
export const SIM_ERROR_NODE_NOT_FOUND = 'SIM_ERROR_NODE_NOT_FOUND'
export const SIM_ERROR_CONCURRENT_GATEWAY_UNSUPPORTED = 'SIM_ERROR_CONCURRENT_GATEWAY_UNSUPPORTED'
export const SIM_ERROR_NO_BRANCH_MATCHED = 'SIM_ERROR_NO_BRANCH_MATCHED'
export const SIM_ERROR_TRIGGER_ENTRY_UNSUPPORTED = 'SIM_ERROR_TRIGGER_ENTRY_UNSUPPORTED'
export const SIM_ERROR_TIMER_UNSUPPORTED = 'SIM_ERROR_TIMER_UNSUPPORTED'
export const SIM_ERROR_SERVICE_ACTION_UNSUPPORTED = 'SIM_ERROR_SERVICE_ACTION_UNSUPPORTED'
export const SIM_ERROR_LOOP_UNSUPPORTED = 'SIM_ERROR_LOOP_UNSUPPORTED'
export const SIM_ERROR_CALLED_PROCESS_UNSUPPORTED = 'SIM_ERROR_CALLED_PROCESS_UNSUPPORTED'
export const SIM_ERROR_EMBEDDED_PROCESS_UNSUPPORTED = 'SIM_ERROR_EMBEDDED_PROCESS_UNSUPPORTED'
export const SIM_ERROR_EXPRESSION_EVALUATION_FAILED = 'SIM_ERROR_EXPRESSION_EVALUATION_FAILED'
export const SIM_ERROR_DEAD_END = 'SIM_ERROR_DEAD_END'
export const SIM_ERROR_CYCLE = 'SIM_ERROR_CYCLE'
export const SIM_ERROR_STEP_LIMIT = 'SIM_ERROR_STEP_LIMIT'
export const SIM_ERROR_RUN_SUPERSEDED = 'SIM_ERROR_RUN_SUPERSEDED'

const VARIABLE_ERROR_KEYS = new Map([
  [SIM_ERROR_VARIABLE_INPUT, 'designer.debug.sim.errorVariableInput'],
  [SIM_ERROR_VARIABLE_TYPE, 'designer.debug.sim.errorVariableType'],
  [SIM_ERROR_VARIABLE_DEFAULT, 'designer.debug.sim.errorVariableDefault'],
])

const NODE_ERROR_KEYS = new Map([
  [SIM_ERROR_NODE_NOT_FOUND, 'designer.debug.sim.errorNodeNotFound'],
  [SIM_ERROR_NO_BRANCH_MATCHED, 'designer.debug.sim.errorNoBranchMatched'],
  [SIM_ERROR_TRIGGER_ENTRY_UNSUPPORTED, 'designer.debug.sim.errorTriggerEntryUnsupported'],
  [SIM_ERROR_TIMER_UNSUPPORTED, 'designer.debug.sim.errorTimerUnsupported'],
  [SIM_ERROR_SERVICE_ACTION_UNSUPPORTED, 'designer.debug.sim.errorServiceActionUnsupported'],
  [SIM_ERROR_ROUTING_UNSUPPORTED, 'designer.debug.sim.errorRoutingUnsupported'],
  [SIM_ERROR_SERVICE_SEMANTICS_UNSUPPORTED, 'designer.debug.sim.errorServiceSemanticsUnsupported'],
  [SIM_ERROR_SCRIPT_UNSUPPORTED, 'designer.debug.sim.errorScriptUnsupported'],
  [SIM_ERROR_SCRIPT_INPUT, 'designer.debug.sim.errorScriptInput'],
  [SIM_ERROR_SCRIPT_OUTPUT, 'designer.debug.sim.errorScriptOutput'],
  [SIM_ERROR_SCRIPT_EXPRESSION, 'designer.debug.sim.errorScriptExpression'],
  [SIM_ERROR_LOOP_UNSUPPORTED, 'designer.debug.sim.errorLoopUnsupported'],
  [SIM_ERROR_CALLED_PROCESS_UNSUPPORTED, 'designer.debug.sim.errorCalledProcessUnsupported'],
  [SIM_ERROR_EMBEDDED_PROCESS_UNSUPPORTED, 'designer.debug.sim.errorEmbeddedProcessUnsupported'],
  [SIM_ERROR_DEAD_END, 'designer.debug.sim.errorDeadEnd'],
  [SIM_ERROR_CYCLE, 'designer.debug.sim.errorCycle'],
  [SIM_ERROR_STEP_LIMIT, 'designer.debug.sim.errorStepLimit'],
])

export function formatSimulationError(
  codeOrMessage: string,
  t: (key: string, opts?: Record<string, unknown>) => string
): string {
  switch (codeOrMessage) {
    case SIM_ERROR_NO_START:
      return t('designer.debug.sim.errorNoStart')
    case SIM_ERROR_MULTIPLE_STARTS:
      return t('designer.debug.sim.errorMultipleStarts')
    case SIM_ERROR_STEP_NOT_PAUSED:
      return t('designer.debug.sim.errorStepNotPaused')
    case SIM_ERROR_CONTINUE_NOT_PAUSED:
      return t('designer.debug.sim.errorContinueNotPaused')
    case SIM_ERROR_CONCURRENT_GATEWAY_UNSUPPORTED:
      return t('designer.debug.sim.errorConcurrentGatewayUnsupported')
    case SIM_ERROR_RUN_SUPERSEDED:
      return t('designer.debug.sim.errorRunSuperseded')
    default: {
      if (codeOrMessage.startsWith(SIM_ERROR_EXPRESSION_EVALUATION_FAILED + ':')) {
        const elementId = codeOrMessage.slice(SIM_ERROR_EXPRESSION_EVALUATION_FAILED.length + 1)
        return t('designer.debug.sim.errorExpressionEvaluationFailed', { elementId })
      }
      const separator = codeOrMessage.indexOf(':')
      const variableErrorKey = VARIABLE_ERROR_KEYS.get(codeOrMessage.slice(0, separator))
      if (separator >= 0 && variableErrorKey)
        return t(variableErrorKey, { variable: codeOrMessage.slice(separator + 1) })
      const nodeErrorKey = NODE_ERROR_KEYS.get(codeOrMessage.slice(0, separator))
      if (separator >= 0 && nodeErrorKey) {
        return t(nodeErrorKey, { nodeId: codeOrMessage.slice(separator + 1) })
      }
      return codeOrMessage
    }
  }
}
