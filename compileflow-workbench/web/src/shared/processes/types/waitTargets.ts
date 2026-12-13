import type { OutputMapping } from './action'
import { requireGeneratedJavaIdentifier } from './javaIdentifiers'

export const WAIT_OUTCOME_TYPE = 'com.alibaba.compileflow.durable.api.wait.WaitOutcome'

interface WaitOutcomeVariable {
  type?: string
  dataType?: string
}

/** Wait outcomes use ordinary declared process variables, including inputs, outputs and defaults. */
export function validateOutcomeVariable(
  target: string | undefined,
  variables: ReadonlyMap<string, WaitOutcomeVariable>
): void {
  if (target === undefined) return
  requireGeneratedJavaIdentifier(target, 'Wait outcomeVariable')
  const variable = variables.get(target)
  if (!variable || (variable.type ?? variable.dataType) !== WAIT_OUTCOME_TYPE) {
    throw new Error(
      `Wait outcomeVariable must name a declared root process ${WAIT_OUTCOME_TYPE} variable`
    )
  }
}

export const WAIT_RESOLVED_AT_TYPE = 'java.time.Instant'

export function validateWaitResolvedAtVariable(
  target: string | undefined,
  variables: ReadonlyMap<string, WaitOutcomeVariable>
): void {
  if (target === undefined) return
  requireGeneratedJavaIdentifier(target, 'Wait resolvedAtVariable')
  const variable = variables.get(target)
  if (!variable || (variable.type ?? variable.dataType) !== WAIT_RESOLVED_AT_TYPE) {
    throw new Error(
      `Wait resolvedAtVariable must name a declared root process ${WAIT_RESOLVED_AT_TYPE} variable`
    )
  }
}

export function validateWaitOutputs(
  properties: {
    waitOutputs?: readonly OutputMapping[]
    outcomeVariable?: string
    resolvedAtVariable?: string
  },
  variables: ReadonlyMap<string, WaitOutcomeVariable>
): void {
  const sources = new Set<string>()
  const targets = new Set<string>()
  for (const target of [properties.outcomeVariable, properties.resolvedAtVariable]) {
    if (target === undefined) continue
    if (targets.has(target)) throw new Error('Wait projection targets must be distinct')
    targets.add(target)
  }
  for (const output of properties.waitOutputs ?? []) {
    if (output.direction !== 'output' || output.dataType !== undefined || 'value' in output) {
      throw new Error('Wait output accepts source and target only')
    }
    requireGeneratedJavaIdentifier(output.source ?? '', 'Wait output source')
    requireGeneratedJavaIdentifier(output.target, 'Wait output target')
    if (!variables.has(output.target))
      throw new Error('Wait output target must name a declared root process variable')
    if (sources.has(output.source!) || targets.has(output.target))
      throw new Error(
        'Wait output sources and targets must be unique and separate from projections'
      )
    sources.add(output.source!)
    targets.add(output.target)
  }
}
