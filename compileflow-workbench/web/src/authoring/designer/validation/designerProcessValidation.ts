import { bpmnDocumentIds, XML_NC_NAME } from '@/shared/processes/types/bpmnIdentifiers'
import type {
  ProcessVariable,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'
import {
  isJavaIdentifier,
  isReservedJavaIdentifier,
} from '@/shared/processes/types/javaIdentifiers'

import { BpmnValidator } from './BpmnValidator'
import { isValidProcessCode } from './processCallReference'
import {
  type TopologyValidationResult,
  validateProcessTopology,
  type ValidationIssue,
  ValidationLevel,
} from './ProcessTopologyValidator'
import { TbbpmValidator } from './TbbpmValidator'

function severityToLevel(severity: 'error' | 'warning' | 'info'): ValidationLevel {
  if (severity === 'error') return ValidationLevel.ERROR
  if (severity === 'warning') return ValidationLevel.WARNING
  return ValidationLevel.INFO
}

function mapNodeValidationErrors(
  errors: Array<{
    elementId: string
    elementType: 'node' | 'connection' | 'process'
    code: string
    params?: Record<string, string | number>
    severity: 'error' | 'warning' | 'info'
  }>
): ValidationIssue[] {
  return errors.map((error) => {
    const isConnection = error.elementType === 'connection'
    return {
      level: severityToLevel(error.severity),
      type: 'property',
      code: error.code,
      params: error.params,
      nodeIds: error.elementType === 'node' ? [error.elementId] : [],
      connectionIds: isConnection ? [error.elementId] : undefined,
    }
  })
}

function summarizeIssues(issues: ValidationIssue[]): TopologyValidationResult {
  const errorCount = issues.filter((i) => i.level === ValidationLevel.ERROR).length
  const warningCount = issues.filter((i) => i.level === ValidationLevel.WARNING).length
  const infoCount = issues.filter((i) => i.level === ValidationLevel.INFO).length

  return {
    valid: errorCount === 0,
    issues,
    errorCount,
    warningCount,
    infoCount,
  }
}

function validateProcessVariables(
  variables: readonly ProcessVariable[] | undefined
): ValidationIssue[] {
  const issues: ValidationIssue[] = []
  const names = new Set<string>()

  for (const variable of variables ?? []) {
    const name = typeof variable.name === 'string' ? variable.name : ''
    const type = typeof variable.type === 'string' ? variable.type : ''

    if (!name.trim()) {
      issues.push({
        level: ValidationLevel.ERROR,
        type: 'property',
        code: 'process.variable.missingName',
        nodeIds: [],
      })
    } else {
      if (!isJavaIdentifier(name)) {
        issues.push({
          level: ValidationLevel.ERROR,
          type: 'property',
          code: 'process.variable.invalidName',
          params: { name },
          nodeIds: [],
        })
      } else if (isReservedJavaIdentifier(name)) {
        issues.push({
          level: ValidationLevel.ERROR,
          type: 'property',
          code: 'process.variable.reservedName',
          params: { name },
          nodeIds: [],
        })
      }

      if (names.has(name)) {
        issues.push({
          level: ValidationLevel.ERROR,
          type: 'property',
          code: 'process.variable.duplicateName',
          params: { name },
          nodeIds: [],
        })
      }
      names.add(name)
    }

    if (!type.trim()) {
      issues.push({
        level: ValidationLevel.ERROR,
        type: 'property',
        code: 'process.variable.missingType',
        params: { name },
        nodeIds: [],
      })
    } else if (type !== type.trim()) {
      issues.push({
        level: ValidationLevel.ERROR,
        type: 'property',
        code: 'process.variable.invalidType',
        params: { name },
        nodeIds: [],
      })
    }

    if (
      variable.inOutType !== 'param' &&
      variable.inOutType !== 'return' &&
      variable.inOutType !== 'inner'
    ) {
      issues.push({
        level: ValidationLevel.ERROR,
        type: 'property',
        code: 'process.variable.invalidDirection',
        params: { name },
        nodeIds: [],
      })
    }
  }

  return issues
}

export function validateDesignerProcess(
  flowDef: UnifiedProcessDefinition
): TopologyValidationResult {
  const topology = validateProcessTopology(flowDef)

  const nodeErrors =
    flowDef.type === 'BPMN'
      ? new BpmnValidator(
          flowDef.nodes,
          flowDef.connections,
          flowDef.variables,
          flowDef.messages,
          bpmnDocumentIds(flowDef)
        ).validateNodeRules()
      : new TbbpmValidator(
          flowDef.nodes,
          flowDef.connections,
          flowDef.variables
        ).validateNodeRules()

  const propertyIssues = mapNodeValidationErrors(nodeErrors)
  if (
    !isValidProcessCode(flowDef.code) ||
    (flowDef.type === 'BPMN' && !XML_NC_NAME.test(flowDef.code))
  ) {
    propertyIssues.push({
      level: ValidationLevel.ERROR,
      type: 'property',
      code: flowDef.type === 'BPMN' ? 'bpmn.invalidProcessCode' : 'process.invalidCode',
      params: { code: flowDef.code },
      nodeIds: [],
    })
  }
  return summarizeIssues([
    ...topology.issues,
    ...validateProcessVariables(flowDef.variables),
    ...propertyIssues,
  ])
}
