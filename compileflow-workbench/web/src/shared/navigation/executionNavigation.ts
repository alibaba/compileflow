import type { ExecutionCapabilities } from '@/shared/api/execution'

import { createDurableRunPath, createOperateExecutionPath } from './routes'

export type ExecutionTarget = ExecutionCapabilities['target']

/** Retained invocation metrics and logs describe ProcessEngine, not Durable Runs. */
export function hasProcessObservability(target: ExecutionTarget | null | undefined): boolean {
  return target === 'PROCESS'
}

/** Execution is a property of the connected host, not a second product. */
export function executionPath(
  target: ExecutionTarget | null | undefined,
  context: { processCode?: string; version?: string } = {}
): string | null {
  if (target === 'PROCESS') return createOperateExecutionPath(context)
  if (target === 'DURABLE') {
    return createDurableRunPath({ code: context.processCode, version: context.version })
  }
  return null
}
