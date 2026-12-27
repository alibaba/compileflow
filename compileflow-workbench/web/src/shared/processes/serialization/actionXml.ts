import {
  type ActionDefinition,
  type EffectPolicy,
  type ActionInvocationDefinition,
  type ActionType,
  type ReconcileActionDefinition,
  type ReconcileInputMapping,
  type VariableMapping,
} from '../types/action'
import type { InvocationPolicy } from '../types/invocationPolicy'

import { escapeXml } from './xmlEscaping'

const XMLNS_NS = 'http://www.w3.org/2000/xmlns/'

export interface ActionXmlDialect {
  namespaceUri: string | null
  prefix: string
}

const TBBPM_ACTION_XML: ActionXmlDialect = {
  namespaceUri: null,
  prefix: '',
}

export const BPMN_ACTION_XML: ActionXmlDialect = {
  namespaceUri: 'http://www.compileflow.org',
  prefix: 'cf:',
}

export function parseActionElement(
  actionElement: Element,
  dialect: ActionXmlDialect = TBBPM_ACTION_XML
): ActionDefinition {
  return parseActionLikeElement(actionElement, 'action', dialect) as ActionDefinition
}

function parseActionLikeElement(
  actionElement: Element,
  elementName: 'action' | 'reconcileAction',
  dialect: ActionXmlDialect
): ActionDefinition | ReconcileActionDefinition {
  const reconcile = elementName === 'reconcileAction'
  assertElementDialect(actionElement, elementName, dialect)
  const actionType = parseActionType(actionElement)
  validateActionShape(actionType, actionElement, dialect, reconcile)
  const children = directChildren(actionElement)
  const policyElement = optionalSingleChild(actionElement, 'invocationPolicy', dialect)
  const effectPolicyElement = optionalSingleChild(actionElement, 'effectPolicy', dialect)

  const action: ActionInvocationDefinition = {
    actionType,
  }

  if (actionType === 'class') {
    action.className = optionalAttribute(actionElement, 'class')
    action.method = optionalAttribute(actionElement, 'method')
  } else if (actionType === 'bean') {
    action.bean = optionalAttribute(actionElement, 'bean')
    action.className = optionalAttribute(actionElement, 'class')
    action.method = optionalAttribute(actionElement, 'method')
  } else if (actionType === 'script') {
    action.language = optionalAttribute(actionElement, 'language')
    action.source = parseActionCode(actionElement, dialect)
  }

  if (reconcile) {
    return {
      ...action,
      inputs: children
        .filter((element) => element.localName === 'input' && matchesDialect(element, dialect))
        .map((element) => parseReconcileInputElement(element, dialect)),
    }
  }

  const processAction: ActionDefinition = {
    ...action,
    execution: parseActionExecution(actionElement),
    mappings: children
      .filter(
        (element) =>
          (element.localName === 'input' || element.localName === 'output') &&
          matchesDialect(element, dialect)
      )
      .map((element) => parseMappedVariableElement(element, dialect)),
  }
  if (policyElement) processAction.invocationPolicy = parseInvocationPolicyElement(policyElement)
  if (effectPolicyElement) {
    processAction.effectPolicy = parseEffectPolicyElement(effectPolicyElement, dialect)
  }
  return processAction
}

function parseReconcileInputElement(
  element: Element,
  dialect: ActionXmlDialect
): ReconcileInputMapping {
  if (element.localName !== 'input' || !matchesDialect(element, dialect)) {
    throw new Error(`Expected ${dialect.prefix}input, received ${element.tagName}`)
  }
  requireOnlyAttributes(element, ['source', 'metadata', 'target', 'dataType'])
  if (element.children.length > 0) {
    throw new Error(`${element.tagName} must not contain child elements`)
  }
  return {
    source: optionalAttribute(element, 'source'),
    metadata: optionalAttribute(element, 'metadata'),
    target: element.getAttribute('target') ?? '',
    dataType: element.getAttribute('dataType') ?? '',
  }
}

// Use the same per-boundary vocabulary when importing and exporting XML.
const MAPPING_XML_ATTRIBUTES = {
  action: {
    input: ['source', 'metadata', 'target', 'dataType', 'value'],
    output: ['target', 'dataType'],
  },
  processCall: {
    input: ['source', 'target', 'value'],
    output: ['source', 'target'],
  },
} as const

function mappingXmlAttributes(direction: VariableMapping['direction'], processCall: boolean) {
  return MAPPING_XML_ATTRIBUTES[processCall ? 'processCall' : 'action'][direction]
}

/** Clipboard drafts can contain extra fields that XML import would reject. */
export function unsupportedMappingFields(mapping: VariableMapping, processCall: boolean) {
  if (mapping.direction !== 'input' && mapping.direction !== 'output') return []
  return unsupportedFields(mapping, [
    'direction',
    ...mappingXmlAttributes(mapping.direction, processCall),
  ])
}

export function parseMappedVariableElement(
  element: Element,
  dialect: ActionXmlDialect = TBBPM_ACTION_XML,
  processCall = false
): VariableMapping {
  const input = element.localName === 'input'
  const output = element.localName === 'output'
  if ((!input && !output) || !matchesDialect(element, dialect)) {
    throw new Error(
      `Expected ${dialect.prefix}input or ${dialect.prefix}output, received ${element.tagName}`
    )
  }
  requireOnlyAttributes(element, mappingXmlAttributes(input ? 'input' : 'output', processCall))
  if (element.children.length > 0) {
    throw new Error(`${element.tagName} must not contain child elements`)
  }
  const target = element.getAttribute('target') ?? ''
  const dataType = processCall ? undefined : optionalAttribute(element, 'dataType')
  const mapping: VariableMapping = input
    ? {
        direction: 'input',
        target,
        dataType,
        source: optionalAttribute(element, 'source'),
        value: optionalAttribute(element, 'value'),
        ...(!processCall ? { metadata: optionalAttribute(element, 'metadata') } : {}),
      }
    : {
        direction: 'output',
        source: processCall ? optionalAttribute(element, 'source') : undefined,
        target,
        ...(processCall ? {} : { dataType }),
      }
  return mapping
}

/** The XML protocol groups inputs before outputs; order within each direction is significant. */
export function orderedVariableMappings(
  mappings: readonly VariableMapping[] = []
): VariableMapping[] {
  if (!Array.isArray(mappings)) throw new Error('Mappings must be an array')
  for (const mapping of mappings) {
    if (mapping.direction !== 'input' && mapping.direction !== 'output') {
      throw new Error('Mapping direction must be input or output')
    }
  }
  return [
    ...mappings.filter((mapping) => mapping.direction === 'input'),
    ...mappings.filter((mapping) => mapping.direction === 'output'),
  ]
}

export function generateActionElementXml(
  action: ActionDefinition,
  indent: string,
  indentUnit: string,
  dialect: ActionXmlDialect = TBBPM_ACTION_XML
): string {
  requireRepresentableAction(action, false)
  const childIndent = indent + indentUnit
  const children = orderedVariableMappings(action.mappings).map((mapping) =>
    generateMappedVariableXml(mapping, childIndent, dialect)
  )
  if (action.actionType === 'script' && action.source !== undefined) {
    children.push(generateActionCodeXml(action.source, childIndent, dialect))
  }
  if (action.invocationPolicy !== undefined) {
    children.push(generateInvocationPolicyXml(action.invocationPolicy, childIndent, dialect))
  }
  if (action.effectPolicy !== undefined) {
    children.push(generateEffectPolicyXml(action.effectPolicy, childIndent, indentUnit, dialect))
  }
  const open = `${indent}<${dialect.prefix}action${actionElementAttributes(action)}`
  if (children.length === 0) return `${open}/>`
  return [open + '>', ...children, `${indent}</${dialect.prefix}action>`].join('\n')
}

function generateReconcileActionXml(
  action: ReconcileActionDefinition,
  indent: string,
  indentUnit: string,
  dialect: ActionXmlDialect
): string {
  requireRepresentableAction(action, true)
  const childIndent = indent + indentUnit
  const inputs = action.inputs === undefined ? [] : action.inputs
  if (!Array.isArray(inputs)) throw new Error('Reconcile inputs must be an array')
  const children = inputs.map((input) => {
    requireSupportedProperties(
      input,
      ['source', 'metadata', 'target', 'dataType'],
      'Reconcile input'
    )
    const attributes = [
      ...optionalXmlAttributes([
        ['source', input.source],
        ['metadata', input.metadata],
      ]),
      `target="${escapeXml(input.target)}"`,
      `dataType="${escapeXml(input.dataType)}"`,
    ]
    return `${childIndent}<${dialect.prefix}input ${attributes.join(' ')}/>`
  })
  if (action.actionType === 'script' && action.source !== undefined) {
    children.push(generateActionCodeXml(action.source, childIndent, dialect))
  }
  const open = `${indent}<${dialect.prefix}reconcileAction${actionElementAttributes(action)}`
  if (children.length === 0) return `${open}/>`
  return [open + '>', ...children, `${indent}</${dialect.prefix}reconcileAction>`].join('\n')
}

export function parseEffectPolicyElement(
  element: Element,
  dialect: ActionXmlDialect = TBBPM_ACTION_XML
): EffectPolicy {
  requireOnlyAttributes(element, [
    'recovery',
    'recoveryPlanVariable',
    'maxAttempts',
    'maxReconcileAttempts',
    'recoveryDelay',
    'maxRecoveryDuration',
  ])
  const recovery = optionalAttribute(element, 'recovery') as EffectPolicy['recovery']
  if (recovery !== undefined && !['manual', 'retry', 'reconcile'].includes(recovery)) {
    throw new Error(`${element.tagName} recovery must be one of: manual, retry, reconcile`)
  }
  const reconcileActionElement = optionalSingleChild(element, 'reconcileAction', dialect)
  const policy: EffectPolicy = {
    recovery,
    recoveryPlanVariable: optionalAttribute(element, 'recoveryPlanVariable'),
    maxAttempts: optionalIntegerAttribute(element, 'maxAttempts'),
    maxReconcileAttempts: optionalIntegerAttribute(element, 'maxReconcileAttempts'),
    recoveryDelay: optionalAttribute(element, 'recoveryDelay'),
    maxRecoveryDuration: optionalAttribute(element, 'maxRecoveryDuration'),
    reconcileAction: reconcileActionElement
      ? (parseActionLikeElement(
          reconcileActionElement,
          'reconcileAction',
          dialect
        ) as ReconcileActionDefinition)
      : undefined,
  }
  directChildren(element).forEach((child) => {
    if (child !== reconcileActionElement) {
      throw new Error(`${element.tagName} contains unsupported child "${child.tagName}"`)
    }
  })
  return policy
}

export function generateEffectPolicyXml(
  policy: EffectPolicy,
  indent: string,
  indentUnit: string,
  dialect: ActionXmlDialect
): string {
  requireSupportedProperties(
    policy,
    [
      'recovery',
      'recoveryPlanVariable',
      'maxAttempts',
      'maxReconcileAttempts',
      'recoveryDelay',
      'maxRecoveryDuration',
      'reconcileAction',
    ],
    'Effect policy'
  )
  const attributes: string[] = []
  appendOptionalAttribute(attributes, 'recovery', policy.recovery)
  appendOptionalAttribute(attributes, 'recoveryPlanVariable', policy.recoveryPlanVariable)
  appendOptionalAttribute(attributes, 'maxAttempts', policy.maxAttempts, 'number')
  appendOptionalAttribute(attributes, 'maxReconcileAttempts', policy.maxReconcileAttempts, 'number')
  appendOptionalAttribute(attributes, 'recoveryDelay', policy.recoveryDelay)
  appendOptionalAttribute(attributes, 'maxRecoveryDuration', policy.maxRecoveryDuration)
  const open = `${indent}<${dialect.prefix}effectPolicy${attributes.length ? ` ${attributes.join(' ')}` : ''}`
  if (policy.reconcileAction === undefined) return `${open}/>`
  return [
    open + '>',
    generateReconcileActionXml(policy.reconcileAction, indent + indentUnit, indentUnit, dialect),
    `${indent}</${dialect.prefix}effectPolicy>`,
  ].join('\n')
}

export function parseInvocationPolicyElement(element: Element): InvocationPolicy {
  requireOnlyAttributes(element, [
    'timeout',
    'attemptTimeout',
    'maxAttempts',
    'initialBackoff',
    'backoffMultiplier',
    'maxBackoff',
    'jitter',
    'retryOn',
    'onFailure',
  ])
  if (element.children.length > 0) throw new Error(`${element.tagName} must not contain children`)
  const jitter = optionalAttribute(element, 'jitter')
  if (jitter !== undefined && jitter !== 'none' && jitter !== 'full') {
    throw new Error('Invocation policy jitter must be one of: none, full')
  }
  const policy: InvocationPolicy = {
    timeout: optionalAttribute(element, 'timeout'),
    attemptTimeout: optionalAttribute(element, 'attemptTimeout'),
    maxAttempts: optionalIntegerAttribute(element, 'maxAttempts'),
    initialBackoff: optionalAttribute(element, 'initialBackoff'),
    backoffMultiplier: optionalNumberAttribute(element, 'backoffMultiplier'),
    maxBackoff: optionalAttribute(element, 'maxBackoff'),
    jitter,
    retryOn: optionalAttribute(element, 'retryOn'),
    onFailure: optionalAttribute(element, 'onFailure'),
  }
  return policy
}

export function generateInvocationPolicyXml(
  policy: InvocationPolicy,
  indent: string,
  dialect: ActionXmlDialect
): string {
  requireSupportedProperties(
    policy,
    [
      'timeout',
      'attemptTimeout',
      'maxAttempts',
      'initialBackoff',
      'backoffMultiplier',
      'maxBackoff',
      'jitter',
      'retryOn',
      'onFailure',
    ],
    'Invocation policy'
  )
  const attributes: string[] = []
  appendOptionalAttribute(attributes, 'timeout', policy.timeout)
  appendOptionalAttribute(attributes, 'attemptTimeout', policy.attemptTimeout)
  appendOptionalAttribute(attributes, 'maxAttempts', policy.maxAttempts, 'number')
  appendOptionalAttribute(attributes, 'initialBackoff', policy.initialBackoff)
  appendOptionalAttribute(attributes, 'backoffMultiplier', policy.backoffMultiplier, 'number')
  appendOptionalAttribute(attributes, 'maxBackoff', policy.maxBackoff)
  appendOptionalAttribute(attributes, 'jitter', policy.jitter)
  appendOptionalAttribute(attributes, 'retryOn', policy.retryOn)
  appendOptionalAttribute(attributes, 'onFailure', policy.onFailure)
  return `${indent}<${dialect.prefix}invocationPolicy${attributes.length ? ` ${attributes.join(' ')}` : ''}/>`
}

const ACTION_IMPLEMENTATION_FIELDS: Readonly<Record<ActionType, readonly string[]>> = {
  class: ['className', 'method'],
  bean: ['bean', 'className', 'method'],
  script: ['language', 'source'],
}

function requireRepresentableAction(action: ActionInvocationDefinition, reconcile: boolean): void {
  const implementationFields = ACTION_IMPLEMENTATION_FIELDS[action.actionType]
  if (!implementationFields) throw new Error(`Unsupported action type "${action.actionType}"`)
  requireSupportedProperties(
    action,
    [
      'actionType',
      ...implementationFields,
      ...(reconcile ? ['inputs'] : ['execution', 'mappings', 'invocationPolicy', 'effectPolicy']),
    ],
    reconcile ? 'Reconcile action' : 'Action'
  )
  if (
    'execution' in action &&
    action.execution !== undefined &&
    action.execution !== 'replayable' &&
    action.execution !== 'effect'
  ) {
    throw new Error('Action execution must be one of: replayable, effect')
  }
}

function unsupportedFields(value: object, allowedProperties: readonly string[]): string[] {
  const allowed = new Set(allowedProperties)
  return Object.entries(value)
    .filter(([name, property]) => property !== undefined && !allowed.has(name))
    .map(([name]) => name)
}

function requireSupportedProperties(
  value: object,
  allowedProperties: readonly string[],
  location: string
): void {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    throw new Error(`${location} must be an object`)
  }
  const unsupported = unsupportedFields(value, allowedProperties)
  if (unsupported.length > 0) {
    throw new Error(`${location} contains unsupported properties: ${unsupported.join(', ')}`)
  }
}

export function generateMappedVariableXml(
  mapping: VariableMapping,
  indent: string,
  dialect: ActionXmlDialect = TBBPM_ACTION_XML,
  processCall = false
): string {
  const input = mapping.direction === 'input'
  if (!input && mapping.direction !== 'output') {
    throw new Error('Mapping direction must be input or output')
  }
  const tag = mapping.direction
  requireSupportedProperties(
    mapping,
    ['direction', ...mappingXmlAttributes(tag, processCall)],
    `${dialect.prefix}${tag}`
  )
  const attributes = optionalXmlAttributes([
    ['source', input || processCall ? mapping.source : undefined],
    ['metadata', input && !processCall ? mapping.metadata : undefined],
  ])
  attributes.push(`target="${escapeXml(mapping.target)}"`)
  attributes.push(
    ...optionalXmlAttributes([
      ['dataType', processCall ? undefined : mapping.dataType],
      ['value', input ? mapping.value : undefined],
    ])
  )
  return `${indent}<${dialect.prefix}${tag} ${attributes.join(' ')}/>`
}

function validateActionShape(
  actionType: string,
  actionElement: Element,
  dialect: ActionXmlDialect,
  reconcile: boolean
): void {
  const allowedAttributes = new Set(['type'])
  const allowedChildren = new Set(['input'])
  if (!reconcile) {
    allowedChildren.add('output')
    allowedAttributes.add('execution')
    allowedChildren.add('invocationPolicy')
    allowedChildren.add('effectPolicy')
  }

  if (actionType === 'class') {
    allowedAttributes.add('class')
    allowedAttributes.add('method')
  } else if (actionType === 'bean') {
    allowedAttributes.add('bean')
    allowedAttributes.add('class')
    allowedAttributes.add('method')
  } else if (actionType === 'script') {
    allowedAttributes.add('language')
    allowedChildren.add('code')
  } else {
    throw new Error(`Unsupported action type "${actionType}"`)
  }

  Array.from(actionElement.attributes).forEach((attribute) => {
    if (attribute.namespaceURI === XMLNS_NS) return
    if (attribute.namespaceURI || !allowedAttributes.has(attribute.localName)) {
      throw new Error(
        `action attribute "${attribute.name}" is not valid for action type "${actionType}"`
      )
    }
  })
  directChildren(actionElement).forEach((child) => {
    if (!matchesDialect(child, dialect) || !allowedChildren.has(child.localName)) {
      throw new Error(
        `action child "${child.tagName}" is not valid for action type "${actionType}"`
      )
    }
  })
  validateActionChildOrder(actionElement, reconcile)

  if (directChildrenNamed(actionElement, 'code', dialect).length > 1) {
    throw new Error(`action type "${actionType}" must contain at most one code element`)
  }
}

function validateActionChildOrder(actionElement: Element, reconcile: boolean): void {
  const ranks: Record<string, number> = {
    input: 0,
    output: 1,
    code: 2,
    invocationPolicy: 3,
    effectPolicy: 4,
  }
  let previous = -1
  directChildren(actionElement).forEach((child) => {
    const rank = ranks[child.localName]
    if (rank === undefined || (reconcile && rank > 2)) return
    if (rank < previous) {
      throw new Error(`${actionElement.tagName} children are not in canonical protocol order`)
    }
    previous = rank
  })
}

function parseActionCode(actionElement: Element, dialect: ActionXmlDialect): string | undefined {
  const codeElement = directChildrenNamed(actionElement, 'code', dialect)[0]
  if (!codeElement) return undefined
  requireOnlyAttributes(codeElement, [])
  if (codeElement.children.length > 0) {
    throw new Error(`${codeElement.tagName} must contain text only`)
  }
  return codeElement.textContent ?? undefined
}

function actionImplementationAttributes(action: ActionInvocationDefinition): string[] {
  switch (action.actionType) {
    case 'class':
      return optionalXmlAttributes([
        ['class', action.className],
        ['method', action.method],
      ])
    case 'bean':
      return optionalXmlAttributes([
        ['bean', action.bean],
        ['class', action.className],
        ['method', action.method],
      ])
    case 'script':
      return optionalXmlAttributes([['language', action.language]])
  }
}

function optionalXmlAttributes(values: Array<[string, string | undefined]>): string[] {
  return values.flatMap(([name, value]) =>
    value === undefined ? [] : [`${name}="${escapeXml(value)}"`]
  )
}

function parseActionExecution(actionElement: Element): ActionDefinition['execution'] {
  const value = actionElement.getAttribute('execution')
  if (value === null) return undefined
  if (value === 'replayable' || value === 'effect') {
    return value
  }
  throw new Error('action execution must be one of: replayable, effect')
}

function actionElementAttributes(action: ActionInvocationDefinition): string {
  const attributes = [`type="${escapeXml(action.actionType)}"`]
  if ('execution' in action && action.execution) attributes.push(`execution="${action.execution}"`)
  attributes.push(...actionImplementationAttributes(action))
  return ` ${attributes.join(' ')}`
}

function generateActionCodeXml(code: string, indent: string, dialect: ActionXmlDialect): string {
  return `${indent}<${dialect.prefix}code>${escapeXml(code)}</${dialect.prefix}code>`
}

function parseActionType(element: Element): ActionType {
  const value = requireNonBlankAttribute(element, 'type')
  if (value === 'class' || value === 'bean' || value === 'script') return value
  throw new Error(`Unsupported action type "${value}"`)
}

function directChildren(element: Element): Element[] {
  return Array.from(element.children)
}

function directChildrenNamed(
  element: Element,
  localName: string,
  dialect: ActionXmlDialect
): Element[] {
  return directChildren(element).filter(
    (child) => child.localName === localName && matchesDialect(child, dialect)
  )
}

function optionalSingleChild(
  element: Element,
  localName: string,
  dialect: ActionXmlDialect
): Element | undefined {
  const children = directChildrenNamed(element, localName, dialect)
  if (children.length > 1) {
    throw new Error(`${element.tagName} must contain at most one ${localName} element`)
  }
  return children[0]
}

function matchesDialect(element: Element, dialect: ActionXmlDialect): boolean {
  return element.namespaceURI === dialect.namespaceUri
}

function assertElementDialect(
  element: Element,
  localName: string,
  dialect: ActionXmlDialect
): void {
  if (element.localName !== localName || !matchesDialect(element, dialect)) {
    throw new Error(`Expected ${dialect.prefix}${localName}, received ${element.tagName}`)
  }
}

function requireOnlyAttributes(element: Element, allowedNames: readonly string[]): void {
  const allowed = new Set(allowedNames)
  Array.from(element.attributes).forEach((attribute) => {
    if (attribute.namespaceURI === XMLNS_NS) return
    if (attribute.namespaceURI || !allowed.has(attribute.localName)) {
      throw new Error(`${element.tagName} contains unsupported attribute "${attribute.name}"`)
    }
  })
}

function requireNonBlankAttribute(element: Element, name: string): string {
  const value = element.getAttribute(name)
  if (value === null || value.trim() === '') {
    throw new Error(`${element.tagName} must declare a non-blank ${name} attribute`)
  }
  return value
}

function optionalAttribute(element: Element, name: string): string | undefined {
  const value = element.getAttribute(name)
  return value === null ? undefined : value
}

function optionalIntegerAttribute(element: Element, name: string): number | undefined {
  const value = element.getAttribute(name)
  if (value === null) return undefined
  if (!/^[+-]?\d+$/.test(value)) {
    throw new Error(`${element.tagName} ${name} must use integer syntax`)
  }
  const parsed = Number(value)
  if (!Number.isSafeInteger(parsed)) {
    throw new Error(`${element.tagName} ${name} must be a safe integer`)
  }
  return parsed
}

function optionalNumberAttribute(element: Element, name: string): number | undefined {
  const value = element.getAttribute(name)
  if (value === null) return undefined
  if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/.test(value)) {
    throw new Error(`${element.tagName} ${name} must use decimal number syntax`)
  }
  const parsed = Number(value)
  if (!Number.isFinite(parsed)) throw new Error(`${element.tagName} ${name} must be a number`)
  return parsed
}

function appendOptionalAttribute(
  attributes: string[],
  name: string,
  value: string | number | undefined,
  expectedType: 'string' | 'number' = 'string'
): void {
  if (value === undefined) return
  if (typeof value !== expectedType) {
    throw new Error(`Action policy ${name} must be a ${expectedType}`)
  }
  attributes.push(`${name}="${escapeXml(String(value))}"`)
}
