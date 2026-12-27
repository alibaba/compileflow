import { unsupportedMappingFields } from '@/shared/processes/serialization/actionXml'
import { type VariableMapping, mappingValueConflict } from '@/shared/processes/types/action'
import {
  isJavaIdentifier,
  isReservedJavaIdentifier,
} from '@/shared/processes/types/javaIdentifiers'
import { isPolicyObject } from '@/shared/processes/types/policyShape'
import { findDirectJavaMutation } from '@/shared/processes/validation/javaConditionExpression'

export interface MappingFinding {
  code: string
  params?: Record<string, string | number>
}

export interface MappingValidationOptions {
  dialect: 'bpmn' | 'tbbpm'
  mappings?: VariableMapping[]
  processCall: boolean
  singleOutput: boolean
  outputDataTypeRequired: boolean
  processVariableNames: ReadonlySet<string>
}

// Java number subclasses supplied by applications are checked by the engine with the application class loader.
const numericOrBooleanType =
  /^(?:byte|short|int|long|float|double|boolean|(?:java\.lang\.)?(?:Byte|Short|Integer|Long|Float|Double|Boolean)|java\.lang\.Number|java\.math\.(?:BigDecimal|BigInteger))$/

export function hasValidMappingShape(mappings: unknown): boolean {
  if (mappings === undefined) return true
  if (!Array.isArray(mappings)) return false
  for (const candidate of mappings) {
    if (!isPolicyObject(candidate)) return false
    const mapping = candidate as Record<string, unknown>
    if (typeof mapping.direction !== 'string') return false
    for (const field of ['target', 'source', 'dataType', 'value', 'metadata']) {
      if (mapping[field] !== undefined && typeof mapping[field] !== 'string') return false
    }
  }
  return true
}

export function mappingFindings({
  dialect,
  mappings,
  processCall,
  singleOutput,
  outputDataTypeRequired,
  processVariableNames,
}: MappingValidationOptions): MappingFinding[] {
  if (mappings === undefined) return []
  if (!hasValidMappingShape(mappings)) return [{ code: `${dialect}.mapping.incomplete` }]
  const findings: MappingFinding[] = []
  const mappingKeys = new Set<string>()
  const outputTargets = new Set<string>()
  let outputCount = 0

  for (const mapping of mappings) {
    if (mapping.direction !== 'input' && mapping.direction !== 'output') {
      findings.push({ code: `${dialect}.mapping.incomplete` })
      continue
    }
    const binding = mappingBinding(mapping, processCall)
    if (hasIncompleteBinding(mapping, binding)) {
      findings.push({ code: `${dialect}.mapping.incomplete` })
    }
    if (hasInvalidDataType(mapping, processCall, outputDataTypeRequired)) {
      findings.push({ code: `${dialect}.mapping.incomplete` })
    }
    if (binding) {
      const key = `${mapping.direction}\u0000${binding}`
      if (mappingKeys.has(key)) {
        findings.push({ code: `${dialect}.mapping.duplicate`, params: { name: binding } })
      }
      mappingKeys.add(key)
    }
    validateMappingInput(mapping, processCall, findings)
    if (mapping.direction === 'output') {
      outputCount += 1
      validateOutputTarget(mapping.target, dialect, processVariableNames, outputTargets, findings)
    }
  }
  if (singleOutput && outputCount > 1) {
    findings.push({ code: `${dialect}.mapping.multipleOutputs` })
  }
  return findings
}

function validateMappingInput(
  mapping: VariableMapping,
  processCall: boolean,
  findings: MappingFinding[]
): void {
  // Keep existing, more specific diagnostics for fields already checked below.
  const unsupported = unsupportedMappingFields(mapping, processCall).filter(
    (name) =>
      name !== 'value' &&
      name !== 'dataType' &&
      !(name === 'metadata' && mapping.direction === 'input')
  )
  if (unsupported.length) {
    findings.push({ code: 'mapping.unsupportedFields', params: { fields: unsupported.join(', ') } })
  }
  validateSourceChoice(mapping, processCall, findings)
  if (mapping.direction !== 'input') return
  if (!processCall) validateInputLiteral(mapping, findings)
  const mutation = findDirectJavaMutation(mapping.source)
  if (mutation) {
    findings.push({ code: 'condition.directMutation', params: { operator: mutation } })
  }
}

function validateSourceChoice(
  mapping: VariableMapping,
  processCall: boolean,
  findings: MappingFinding[]
): void {
  if (
    mapping.direction === 'input' &&
    mapping.metadata !== undefined &&
    (processCall || mapping.source !== undefined || mapping.value !== undefined)
  ) {
    findings.push({ code: 'mapping.inapplicableMetadata' })
  }
  const valueConflict = mappingValueConflict(mapping)
  if (valueConflict) {
    findings.push({
      code: 'mapping.inapplicableValue',
      params: { reason: valueConflict },
    })
  }
}

function validateInputLiteral(mapping: VariableMapping, findings: MappingFinding[]): void {
  if (
    mapping.direction === 'input' &&
    mapping.value !== undefined &&
    !mapping.value.trim() &&
    mapping.dataType &&
    numericOrBooleanType.test(mapping.dataType)
  ) {
    findings.push({
      code: 'mapping.blankTypedLiteral',
      params: { target: mapping.target, type: mapping.dataType },
    })
  }
}

function hasIncompleteBinding(mapping: VariableMapping, binding: string | undefined): boolean {
  return (
    !binding?.trim() ||
    binding !== binding.trim() ||
    !isJavaIdentifier(binding) ||
    isReservedJavaIdentifier(binding) ||
    !mapping.target?.trim() ||
    mapping.target !== mapping.target.trim() ||
    (mapping.direction === 'input' &&
      (mapping.source === undefined
        ? mapping.value === undefined && mapping.metadata === undefined
        : !mapping.source.trim()))
  )
}

function mappingBinding(mapping: VariableMapping, processCall: boolean): string | undefined {
  if (mapping.direction === 'input') return mapping.target
  return processCall ? mapping.source : mapping.target
}

function hasInvalidDataType(
  mapping: VariableMapping,
  processCall: boolean,
  outputDataTypeRequired: boolean
): boolean {
  if (processCall) return mapping.dataType !== undefined
  if (mapping.dataType !== undefined && mapping.dataType !== mapping.dataType.trim()) return true
  return (mapping.direction === 'input' || outputDataTypeRequired) && !mapping.dataType?.trim()
}

function validateOutputTarget(
  rawTarget: string | undefined,
  dialect: MappingValidationOptions['dialect'],
  processVariableNames: ReadonlySet<string>,
  outputTargets: Set<string>,
  findings: MappingFinding[]
): void {
  const target = rawTarget?.trim()
  if (!target) {
    findings.push({ code: `${dialect}.mapping.missingOutputTarget` })
    return
  }
  if (!processVariableNames.has(target)) {
    findings.push({
      code: `${dialect}.mapping.unknownOutputTarget`,
      params: { target },
    })
  }
  if (outputTargets.has(target)) {
    findings.push({
      code: `${dialect}.mapping.duplicateOutputTarget`,
      params: { target },
    })
  }
  outputTargets.add(target)
}
