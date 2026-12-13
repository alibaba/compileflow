import {
  type ActionDefinition,
  type ActionInvocationDefinition,
  type ReconcileActionDefinition,
  EFFECT_ID_METADATA,
  persistedEffectRequestFields,
} from '@/shared/processes/types/action'
import {
  EFFECT_RECOVERY_PLAN_TYPE,
  validateEffectPolicy,
} from '@/shared/processes/types/effectPolicy'
import { isExactIdentity } from '@/shared/processes/types/exactIdentity'
import {
  isJavaClassName,
  isJavaIdentifier,
  isReservedJavaIdentifier,
} from '@/shared/processes/types/javaIdentifiers'
import { isPolicyObject } from '@/shared/processes/types/policyShape'
import { isSymbolicIdentifier } from '@/shared/processes/types/symbolicIdentifier'
import type { VisibleVariableTypes } from '@/shared/processes/types/visibleActionVariables'

import { hasValidMappingShape } from './mappingValidation'

export interface ActionFinding {
  code: string
  params?: Record<string, string | number>
}

export function actionFindings(
  action: ActionDefinition | undefined,
  visibleVariables?: VisibleVariableTypes
): ActionFinding[] {
  const actionType = action?.actionType
  if (!action || !actionType) {
    return [{ code: 'action.missingType' }]
  }
  if (!hasValidMappingShape(action.mappings)) {
    return [invalidEffectPolicy('Invalid Action mappings: expected an array of mapping objects')]
  }

  return [
    ...(action.execution !== undefined &&
    action.execution !== 'replayable' &&
    action.execution !== 'effect'
      ? [{ code: 'action.invalidExecution' }]
      : []),
    ...invocationFindings(action),
    ...effectInputFindings(action),
    ...(action.execution === 'effect' && action.invocationPolicy !== undefined
      ? [{ code: 'invocationPolicy.inapplicable' }]
      : []),
    ...effectPolicyFindings(action, visibleVariables),
  ]
}

function effectInputFindings(action: ActionDefinition): ActionFinding[] {
  const findings: ActionFinding[] = []
  for (const mapping of action.mappings ?? []) {
    if (mapping.direction !== 'input') continue
    if (mapping.source !== undefined && isReservedJavaIdentifier(mapping.source)) {
      findings.push(
        invalidEffectPolicy(`Input source uses an engine-reserved name: ${mapping.source}`)
      )
    }
    if (mapping.metadata === undefined) continue
    if (mapping.metadata !== EFFECT_ID_METADATA) {
      findings.push(invalidEffectPolicy(`Unsupported Effect metadata: ${mapping.metadata}`))
    } else if (action.execution !== 'effect') {
      findings.push(invalidEffectPolicy('Effect ID input requires execution="effect"'))
    } else {
      addFinding(findings, effectIdTypeFinding(mapping.dataType))
    }
  }
  return findings
}

export function reconcileActionFindings(
  action: ReconcileActionDefinition | undefined,
  requestFields?: ReadonlySet<string>
): ActionFinding[] {
  if (action === undefined) return [{ code: 'action.missingType' }]
  if (!isPolicyObject(action)) {
    return [invalidEffectPolicy('Invalid reconcileAction: expected an object')]
  }
  const fields = ['actionType', 'className', 'method', 'bean', 'language', 'source'] as const
  for (const field of fields) {
    if (action[field] !== undefined && typeof action[field] !== 'string') {
      return [invalidEffectPolicy(`Invalid reconcileAction ${field}: expected string`)]
    }
  }
  if (!action.actionType) return [{ code: 'action.missingType' }]
  if (action.inputs !== undefined) {
    if (!Array.isArray(action.inputs)) {
      return [invalidEffectPolicy('Invalid reconcile inputs: expected an array')]
    }
    for (const input of action.inputs) {
      if (!isPolicyObject(input)) {
        return [invalidEffectPolicy('Invalid reconcile input: expected an object')]
      }
    }
  }
  return [...invocationFindings(action), ...reconcileInputFindings(action, requestFields)]
}

function invocationFindings(action: ActionInvocationDefinition): ActionFinding[] {
  const actionType: unknown = action.actionType
  return (() => {
    switch (actionType) {
      case 'class':
        return [
          ...javaClassFindings(action.className),
          ...optionalJavaMethodFindings(action.method),
        ]
      case 'bean':
        return [
          ...exactIdentityFindings(action.bean, 'action.missingBean', 'action.invalidBean'),
          ...javaClassFindings(action.className),
          ...optionalJavaMethodFindings(action.method),
        ]
      case 'script':
        return [
          ...symbolicNameFindings(action.language),
          ...requiredTextFinding(action.source, 'action.missingScriptSource'),
        ]
      default:
        return [
          {
            code: 'action.unsupportedType',
            params: { actionType: typeof actionType === 'string' ? actionType : typeof actionType },
          },
        ]
    }
  })()
}

function effectPolicyFindings(
  action: ActionDefinition,
  visibleVariables?: VisibleVariableTypes
): ActionFinding[] {
  if (action.effectPolicy === undefined) return []
  try {
    validateEffectPolicy(action.effectPolicy, action.execution)
  } catch (error) {
    return [
      {
        code: 'effectPolicy.invalid',
        params: { message: error instanceof Error ? error.message : String(error) },
      },
    ]
  }
  const findings: ActionFinding[] = []
  const name = action.effectPolicy.recoveryPlanVariable
  if (name !== undefined && visibleVariables !== undefined) {
    if (!visibleVariables.has(name)) {
      findings.push({ code: 'effectPolicy.recoveryPlanVariableUnknown', params: { name } })
    } else if (visibleVariables.get(name) !== EFFECT_RECOVERY_PLAN_TYPE) {
      findings.push({ code: 'effectPolicy.recoveryPlanVariableType', params: { name } })
    }
  }
  if (action.effectPolicy.reconcileAction !== undefined) {
    const requestFields = persistedEffectRequestFields(action.mappings)
    findings.push(...reconcileActionFindings(action.effectPolicy.reconcileAction, requestFields))
  }
  return findings
}

function reconcileInputFindings(
  action: ReconcileActionDefinition,
  requestFields: ReadonlySet<string> | undefined
): ActionFinding[] {
  const findings: ActionFinding[] = []
  const targets = new Set<string>()
  for (const input of action.inputs ?? []) {
    if (input.metadata !== undefined) {
      if (input.source !== undefined) {
        findings.push(
          invalidEffectPolicy('Reconcile input must declare exactly one of source or metadata')
        )
      }
      if (typeof input.metadata !== 'string') {
        findings.push(invalidEffectPolicy('Invalid reconcile input metadata: expected string'))
      } else if (input.metadata !== EFFECT_ID_METADATA) {
        findings.push(invalidEffectPolicy(`Unsupported Effect metadata: ${input.metadata}`))
      } else if (typeof input.dataType === 'string') {
        addFinding(findings, effectIdTypeFinding(input.dataType))
      }
    } else {
      addFinding(findings, reconcileSourceFinding(input.source, requestFields))
    }
    addFinding(findings, reconcileTargetFinding(input.target, targets))
    targets.add(input.target)
    if (typeof input.dataType !== 'string') {
      findings.push(invalidEffectPolicy('Invalid reconcile input dataType: expected string'))
    } else if (!input.dataType.trim() || input.dataType !== input.dataType.trim()) {
      findings.push(invalidEffectPolicy(`Invalid reconcile input dataType: ${input.dataType}`))
    }
  }
  return findings
}

// String is final. Its implemented interfaces are the only other legal declared reference types.
// The server checks parameterized Comparable declarations against the Java compiler.
const stringSupertypes = new Set([
  'String',
  'java.lang.String',
  'Object',
  'java.lang.Object',
  'java.lang.CharSequence',
  'java.io.Serializable',
  'java.lang.Comparable',
  'java.lang.constant.Constable',
  'java.lang.constant.ConstantDesc',
])

function effectIdTypeFinding(type: string | undefined): ActionFinding | undefined {
  if (!type?.trim()) return
  const raw = type.replace(/\s/g, '').split('<', 1)[0]
  if (!stringSupertypes.has(raw) || type.trimEnd().endsWith(']')) {
    return { code: 'effectPolicy.effectIdType', params: { type } }
  }
}

function reconcileSourceFinding(
  source: string | undefined,
  requestFields: ReadonlySet<string> | undefined
): ActionFinding | undefined {
  if (typeof source !== 'string') {
    return invalidEffectPolicy('Invalid reconcile input source: expected string')
  }
  if (!source || source !== source.trim() || !isJavaIdentifier(source)) {
    return invalidEffectPolicy(`Invalid reconcile input source: ${source}`)
  }
  if (isReservedJavaIdentifier(source)) {
    return invalidEffectPolicy(`Input source uses an engine-reserved name: ${source}`)
  }
  if (requestFields && !requestFields.has(source)) {
    return invalidEffectPolicy(`Reconcile input references unknown Effect request field: ${source}`)
  }
}

function reconcileTargetFinding(
  target: string,
  targets: ReadonlySet<string>
): ActionFinding | undefined {
  if (typeof target !== 'string') {
    return invalidEffectPolicy('Invalid reconcile input target: expected string')
  }
  if (target !== target.trim() || !isJavaIdentifier(target) || isReservedJavaIdentifier(target)) {
    return invalidEffectPolicy(`Invalid reconcile input target: ${target}`)
  }
  if (targets.has(target)) {
    return invalidEffectPolicy(`Duplicate reconcile input target: ${target}`)
  }
}

function addFinding(findings: ActionFinding[], finding: ActionFinding | undefined): void {
  if (finding) findings.push(finding)
}

function invalidEffectPolicy(message: string): ActionFinding {
  return { code: 'effectPolicy.invalid', params: { message } }
}

function javaClassFindings(value: unknown): ActionFinding[] {
  if (value === undefined || value === null) return [{ code: 'action.missingClass' }]
  if (typeof value !== 'string') return [{ code: 'action.invalidClass' }]
  if (!value.trim()) return [{ code: 'action.missingClass' }]
  return value === value.trim() && isJavaClassName(value) ? [] : [{ code: 'action.invalidClass' }]
}

function optionalJavaMethodFindings(value: unknown): ActionFinding[] {
  if (value === undefined) return []
  if (typeof value !== 'string') return [{ code: 'action.invalidMethod' }]
  return value === value.trim() && isJavaIdentifier(value) ? [] : [{ code: 'action.invalidMethod' }]
}

function symbolicNameFindings(value: unknown): ActionFinding[] {
  if (value === undefined || value === null) return [{ code: 'action.missingScriptLanguage' }]
  if (typeof value !== 'string') return [{ code: 'action.invalidScriptLanguage' }]
  if (!value.trim()) return [{ code: 'action.missingScriptLanguage' }]
  return isSymbolicIdentifier(value) ? [] : [{ code: 'action.invalidScriptLanguage' }]
}

function exactIdentityFindings(
  value: unknown,
  missingCode: string,
  invalidCode: string
): ActionFinding[] {
  if (value === undefined || value === null) return [{ code: missingCode }]
  if (typeof value !== 'string') return [{ code: invalidCode }]
  if (!value.trim()) return [{ code: missingCode }]
  return isExactIdentity(value) ? [] : [{ code: invalidCode }]
}

function requiredTextFinding(
  value: unknown,
  code: string,
  params?: Record<string, string | number>
): ActionFinding[] {
  return typeof value === 'string' && value.trim() ? [] : [{ code, params }]
}
