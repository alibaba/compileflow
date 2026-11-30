import { toError } from '@/shared/errors'

import { safeParseTbbpmNode } from '../schemas/tbbpmSchemas'
import type { ActionDefinition, VariableMapping, OutputMapping } from '../types/action'
import type { ProcessVariable, TbbpmProcessDefinition } from '../types/flowDefinition'
import { requireGeneratedJavaIdentifier } from '../types/javaIdentifiers'
import { findInapplicableTbbpmNodeProperties } from '../types/nodePropertyContracts'
import {
  getTbbpmChildNodeTypes,
  isTbbpmNodeType,
  TBBPM_NODE_SIZES,
  TBBPM_STRUCTURED_SCOPE_CHILD_NODE_TYPES,
  type TbbpmConnection,
  type TbbpmNode,
  type TbbpmNodeType,
  type TbbpmVar,
} from '../types/tbbpm'
import { WAIT_DEADLINE_PROPERTIES } from '../types/waitDeadline'

import {
  generateActionElementXml,
  generateMappedVariableXml,
  orderedVariableMappings,
  parseActionElement,
  parseMappedVariableElement,
} from './actionXml'
import { readConnectionGeometry, writeConnectionGeometry } from './connectionGeometry'
import { escapeXml } from './xmlEscaping'
import { requireSupportedXmlText, validateXmlInput } from './xmlInputValidation'
import type { GenerateOptions, ParseOptions, ParseResult, ParseWarning } from './xmlTypes'

// ==================== XML Parsing ====================

type BpmRootResult =
  | { element: Element; error?: never }
  | { element?: never; error: NonNullable<ParseResult<TbbpmProcessDefinition>['error']> }

interface TbbpmNodeElement {
  element: Element
  id: string
  parentId?: string
  tagName: TbbpmNodeType
}

export function parseTbbpmXml(
  xml: string,
  options: ParseOptions = {}
): ParseResult<TbbpmProcessDefinition> {
  const warnings: ParseWarning[] = []

  const validationResult = validateXmlInput(xml)
  if (!validationResult.success) {
    return { success: false, error: validationResult.error }
  }
  const validatedXml = validationResult.data!

  try {
    const rootResult = parseBpmRoot(validatedXml)
    if (rootResult.error) {
      return { success: false, error: rootResult.error }
    }

    const bpmElement = rootResult.element
    requireSupportedXmlText(
      bpmElement,
      (element) => element.namespaceURI === null && element.localName === 'code'
    )
    requireOnlyAttributes(bpmElement, ['code', 'name', 'description'])
    const code = requireNonBlankAttribute(bpmElement, 'code')
    const name = bpmElement.getAttribute('name') ?? code
    const description = bpmElement.getAttribute('description') ?? undefined
    const vars: TbbpmVar[] = parseProcessVars(bpmElement)
    const nodeElements = getAllTbbpmNodeElements(bpmElement)
    const nodes = parseTbbpmNodes(nodeElements)
    const connections = parseTbbpmConnections(nodeElements)
    requireUniqueProcessVariableNames(vars)

    if (options.validate) {
      validateNodeReferences(nodes, connections, warnings)
    }
    if (options.schemaValidate) {
      validateTbbpmNodeSchemas(nodes, warnings)
    }

    const flowDefinition: TbbpmProcessDefinition = {
      id: code,
      code,
      name,
      description,
      type: 'TBBPM',
      nodes,
      connections,
      variables: vars.map((v) => ({
        name: v.name,
        type: v.dataType,
        defaultValue: v.defaultValue,
        description: v.description,
        inOutType: v.inOutType,
      })),
      properties: {},
    }

    return {
      success: true,
      data: flowDefinition,
      warnings: warnings.length > 0 ? warnings : undefined,
    }
  } catch (error) {
    return {
      success: false,
      error: { code: 'UNKNOWN_ERROR', message: toError(error).message, details: error },
    }
  }
}

function parseBpmRoot(xml: string): BpmRootResult {
  const doc = new DOMParser().parseFromString(xml, 'text/xml')
  const parseError = doc.querySelector('parsererror')
  if (parseError) {
    return {
      error: {
        code: 'PARSE_ERROR',
        message: 'Failed to parse XML',
        details: parseError.textContent,
      },
    }
  }
  const bpmElement = doc.documentElement
  if (!bpmElement || bpmElement.tagName !== 'bpm') {
    return { error: { code: 'INVALID_ROOT', message: 'Root element must be <bpm>' } }
  }
  return { element: bpmElement }
}

function parseTbbpmNodes(nodeElements: TbbpmNodeElement[]): TbbpmNode[] {
  const nodes: TbbpmNode[] = []
  nodeElements.forEach((entry, index) => {
    const node = parseTbbpmNode(entry, index)
    if (node) nodes.push(node)
  })
  return nodes
}

function parseTbbpmConnections(nodeElements: TbbpmNodeElement[]): TbbpmConnection[] {
  const connections: TbbpmConnection[] = []
  const usedIds = new Set(nodeElements.map(({ id }) => id))
  let nextIndex = 0
  nodeElements.forEach(({ element, id: sourceId }) => {
    element.querySelectorAll(':scope > transition').forEach((trans) => {
      let id: string
      do {
        id = `transition_${nextIndex++}`
      } while (usedIds.has(id))
      usedIds.add(id)
      connections.push(parseTbbpmTransition(trans, sourceId, id))
    })
  })
  return connections
}

function validateTbbpmNodeSchemas(nodes: TbbpmNode[], warnings: ParseWarning[]): void {
  nodes.forEach((node) => {
    const result = safeParseTbbpmNode(node)
    if (!result.success) {
      const detail = result.error.issues.map((i) => `${i.path.join('.')}: ${i.message}`).join('; ')
      warnings.push({
        code: 'SCHEMA_VALIDATION_WARNING',
        message: `Node ${node.id} schema validation: ${detail}`,
        location: node.id,
      })
    }
  })
}

function parseProcessVars(bpmElement: Element): TbbpmVar[] {
  return Array.from(bpmElement.children)
    .filter((el) => el.tagName === 'var')
    .map(parseTbbpmVar)
}

function parseTbbpmVar(el: Element): TbbpmVar {
  requireOnlyAttributes(el, ['name', 'description', 'dataType', 'defaultValue', 'inOutType'])
  if (el.children.length > 0) throw new Error('var must not contain child elements')
  const inOutType = requireNonBlankAttribute(el, 'inOutType')
  if (inOutType !== 'param' && inOutType !== 'return' && inOutType !== 'inner') {
    throw new Error(`var inOutType must be param, return, or inner: ${inOutType}`)
  }
  const dataType = requireNonBlankAttribute(el, 'dataType')
  if (dataType !== dataType.trim()) {
    throw new Error('TBBPM process variable dataType must not contain surrounding whitespace')
  }
  const variable: TbbpmVar = {
    name: requireNonBlankAttribute(el, 'name'),
    inOutType,
    dataType,
    description: el.getAttribute('description') ?? undefined,
    defaultValue: el.hasAttribute('defaultValue')
      ? (el.getAttribute('defaultValue') ?? undefined)
      : undefined,
  }
  requireGeneratedJavaIdentifier(variable.name, 'TBBPM process variable name')
  return variable
}

function getAllTbbpmNodeElements(bpmElement: Element): TbbpmNodeElement[] {
  const result: TbbpmNodeElement[] = []
  const ids = new Set<string>()

  const collect = (container: Element, parentId?: string, containerType?: TbbpmNodeType) => {
    const allowedChildren = containerType ? getTbbpmChildNodeTypes(containerType) : undefined
    Array.from(container.children).forEach((element) => {
      requireNoNamespace(element)
      if (element.localName === 'var' && !parentId) return
      if (element.localName === 'transition' && parentId) return
      if (element.localName === 'output' && container.localName === 'foreach') return
      if (!isTbbpmNodeType(element.localName)) {
        throw new Error(`${container.localName} contains unsupported child "${element.localName}"`)
      }

      const tagName = element.localName
      if (parentId && !allowedChildren?.has(tagName)) {
        throw new Error(`${tagName} is not allowed inside ${container.localName} ${parentId}`)
      }
      const id = requireNonBlankAttribute(element, 'id')
      if (ids.has(id)) throw new Error(`TBBPM node ids must be globally unique: ${id}`)
      ids.add(id)
      result.push({ element, id, parentId, tagName })
      if (tagName === 'while' || tagName === 'foreach' || tagName === 'subBpm') {
        collect(element, id, tagName)
      }
    })
  }

  collect(bpmElement)
  return result
}

function parseTbbpmNode(
  { element, id, parentId, tagName }: TbbpmNodeElement,
  layoutIndex: number
): TbbpmNode | null {
  validateNodeAttributes(element, tagName)
  validateNodeChildren(element, tagName)
  const { x, y, width, height } = parseNodeGeometry(element, layoutIndex, tagName)
  const properties: TbbpmNode['properties'] = {}
  appendNodeSpecificProperties(tagName, element, properties)

  return {
    id,
    parentId,
    type: tagName,
    name: parseNodeDisplayName(element, tagName, id),
    documentation: element.getAttribute('description') ?? undefined,
    position: { x: x || 0, y: y || 0 },
    size: { width: width || 100, height: height || 80 },
    properties,
    metadata: { editable: true, deletable: tagName !== 'start' },
  }
}

function parseNodeDisplayName(element: Element, tagName: TbbpmNodeType, id: string): string {
  if (tagName === 'note') {
    return element.getAttribute('name') ?? element.getAttribute('comment') ?? id
  }
  return element.getAttribute('name') ?? id
}

function parseNodeGeometry(
  element: Element,
  layoutIndex: number,
  nodeType: TbbpmNodeType
): {
  x: number
  y: number
  width: number
  height: number
} {
  const value = element.getAttribute('g')?.trim()
  if (!value) {
    return { x: 80 + layoutIndex * 280, y: 80, ...TBBPM_NODE_SIZES[nodeType] }
  }
  const geometry = value.split(',')
  if (geometry.length !== 4) {
    throw new Error(`${element.localName} g must contain x,y,width,height`)
  }
  const [x, y, width, height] = geometry.map(Number)
  if (![x, y, width, height].every(Number.isFinite) || width <= 0 || height <= 0) {
    throw new Error(`${element.localName} g must contain finite values and positive dimensions`)
  }
  return { x, y, width, height }
}

function appendNodeSpecificProperties(
  tagName: TbbpmNodeType,
  element: Element,
  properties: TbbpmNode['properties']
): void {
  switch (tagName) {
    case 'autoTask':
    case 'scriptTask':
      appendActionNodeProperties(element, properties)
      break
    case 'waitTask':
      appendWaitNodeProperties(element, properties)
      break
    case 'timerTask':
      appendTimerTaskProperties(element, properties)
      break
    case 'bpmCall':
      appendBpmCallProperties(element, properties)
      break
    case 'subBpm':
      break
    case 'while':
      appendWhileProperties(element, properties)
      break
    case 'foreach':
      appendForEachProperties(element, properties)
      break
    case 'break':
    case 'continue':
      properties.condition = optionalAttribute(element, 'condition')
      break
    case 'note':
      appendNoteProperties(element, properties)
      break
  }
}

function appendActionNodeProperties(element: Element, properties: TbbpmNode['properties']): void {
  const actionEl = optionalDirectChild(element, 'action')
  if (actionEl) {
    properties.action = parseAction(actionEl)
  }
}

function appendWaitNodeProperties(element: Element, properties: TbbpmNode['properties']): void {
  properties.outcomeVariable = optionalAttribute(element, 'outcomeVariable')
  properties.resolvedAtVariable = optionalAttribute(element, 'resolvedAtVariable')
  const outputs = Array.from(element.children).filter((child) => child.localName === 'output')
  if (outputs.length > 0) {
    let transitionSeen = false
    for (const child of Array.from(element.children)) {
      if (child.localName === 'transition') transitionSeen = true
      if (child.localName === 'output' && transitionSeen) {
        throw new Error('Wait output must precede transitions')
      }
    }
    properties.waitOutputs = outputs.map(
      (output) => parseMappedVariableElement(output, undefined, true) as OutputMapping
    )
  }
  for (const key of WAIT_DEADLINE_PROPERTIES) {
    properties[key] = element.hasAttribute(key) ? element.getAttribute(key)! : undefined
  }
  properties.event = optionalAttribute(element, 'event')
}

function appendTimerTaskProperties(element: Element, properties: TbbpmNode['properties']): void {
  for (const attribute of [
    'duration',
    'durationExpression',
    'wakeAt',
    'wakeAtExpression',
  ] as const) {
    if (element.hasAttribute(attribute)) properties[attribute] = element.getAttribute(attribute)!
  }
}

function optionalDirectChild(parent: Element, name: string): Element | undefined {
  const matches = Array.from(parent.children).filter((child) => child.localName === name)
  if (matches.length > 1) {
    throw new Error(`${parent.localName} must declare at most one ${name} element`)
  }
  return matches[0]
}

function appendBpmCallProperties(element: Element, properties: TbbpmNode['properties']): void {
  properties.code = optionalAttribute(element, 'code')
  properties.classpath = optionalAttribute(element, 'classpath')
  properties.version = optionalAttribute(element, 'version')

  const callMappings = Array.from(element.querySelectorAll(':scope > input, :scope > output')).map(
    parseMappedTbbpmVar
  )
  if (callMappings.length > 0) properties.callMappings = callMappings
}

function appendForEachProperties(element: Element, properties: TbbpmNode['properties']): void {
  const execution = element.getAttribute('execution')
  if (execution !== null) {
    if (execution !== 'sequential' && execution !== 'parallel') {
      throw new Error('foreach execution must be sequential or parallel')
    }
    properties.execution = execution
  }
  properties.collection = optionalAttribute(element, 'collection')
  properties.item = optionalAttribute(element, 'item')
  properties.itemType = optionalAttribute(element, 'itemType')
  properties.index = optionalAttribute(element, 'index')
  const output = optionalDirectChild(element, 'output')
  if (output) {
    if (element.firstElementChild !== output) {
      throw new Error('foreach output must precede transitions and body nodes')
    }
    requireOnlyAttributes(output, ['target', 'source'])
    if (output.children.length > 0) {
      throw new Error('foreach output must not contain child elements')
    }
    properties.output = {
      target: output.getAttribute('target') ?? '',
      source: output.getAttribute('source') ?? '',
    }
  }
}

function appendWhileProperties(element: Element, properties: TbbpmNode['properties']): void {
  properties.condition = optionalAttribute(element, 'condition')
  properties.index = optionalAttribute(element, 'index')
  const declaredLimit = optionalAttribute(element, 'maxIterations')
  if (declaredLimit !== undefined) {
    const maxIterations = /^[+-]?\d+$/.test(declaredLimit) ? Number(declaredLimit) : Number.NaN
    if (!Number.isSafeInteger(maxIterations)) {
      throw new Error('while maxIterations must use a safe integer')
    }
    properties.maxIterations = maxIterations
  }
}

function appendNoteProperties(element: Element, properties: TbbpmNode['properties']): void {
  properties.comment = element.getAttribute('comment') ?? undefined
}

function requireNonBlankAttribute(element: Element, attribute: string): string {
  const value = element.getAttribute(attribute)
  if (value === null || value.trim() === '') {
    throw new Error(`${element.localName} must declare a non-blank ${attribute} attribute`)
  }
  return value
}

function optionalAttribute(element: Element, attribute: string): string | undefined {
  return element.getAttribute(attribute) ?? undefined
}

function requireNoNamespace(element: Element): void {
  if (element.namespaceURI) {
    throw new Error(`TBBPM ${element.localName} must not use a namespace: ${element.namespaceURI}`)
  }
}

function requireOnlyAttributes(element: Element, allowed: readonly string[]): void {
  requireNoNamespace(element)
  const allowedSet = new Set(allowed)
  Array.from(element.attributes).forEach((attribute) => {
    if (attribute.namespaceURI === 'http://www.w3.org/2000/xmlns/') return
    if (!allowedSet.has(attribute.name)) {
      throw new Error(
        `${element.localName} attribute "${attribute.name}" is not part of the TBBPM contract`
      )
    }
  })
}

function validateNodeAttributes(element: Element, type: TbbpmNodeType): void {
  const common = ['id', 'name', 'description', 'g']
  switch (type) {
    case 'waitTask':
      requireOnlyAttributes(element, [
        ...common,
        'event',
        ...WAIT_DEADLINE_PROPERTIES,
        'outcomeVariable',
        'resolvedAtVariable',
      ])
      break
    case 'timerTask':
      requireOnlyAttributes(element, [
        ...common,
        'duration',
        'durationExpression',
        'wakeAt',
        'wakeAtExpression',
      ])
      break
    case 'bpmCall':
      requireOnlyAttributes(element, [...common, 'code', 'classpath', 'version'])
      break
    case 'subBpm':
      requireOnlyAttributes(element, common)
      break
    case 'while':
      requireOnlyAttributes(element, [...common, 'condition', 'index', 'maxIterations'])
      break
    case 'foreach':
      requireOnlyAttributes(element, [
        ...common,
        'execution',
        'collection',
        'item',
        'index',
        'itemType',
      ])
      break
    case 'break':
    case 'continue':
      requireOnlyAttributes(element, [...common, 'condition'])
      break
    case 'note':
      requireOnlyAttributes(element, ['id', 'name', 'description', 'comment', 'g'])
      break
    default:
      requireOnlyAttributes(element, common)
      break
  }
}

function validateNodeChildren(element: Element, type: TbbpmNodeType): void {
  const allowed = TBBPM_NODE_CHILD_TYPES[type]
  Array.from(element.children).forEach((child) => {
    requireNoNamespace(child)
    if (!allowed.has(child.localName)) {
      throw new Error(`${element.localName} contains unsupported child "${child.localName}"`)
    }
  })
}

function parseAction(actionEl: Element): ActionDefinition {
  return parseActionElement(actionEl)
}

function parseMappedTbbpmVar(el: Element): VariableMapping {
  return parseMappedVariableElement(el, undefined, true)
}

function requireUniqueProcessVariableNames(variables: ReadonlyArray<Pick<TbbpmVar, 'name'>>): void {
  const names = new Set<string>()
  variables.forEach((variable) => {
    if (names.has(variable.name)) {
      throw new Error(`TBBPM process variable names must be unique: ${variable.name}`)
    }
    names.add(variable.name)
  })
}

function parseTbbpmTransition(trans: Element, sourceId: string, id: string): TbbpmConnection {
  requireOnlyAttributes(trans, ['name', 'to', 'g', 'condition'])
  if (trans.children.length > 0) throw new Error('transition must not contain child elements')
  const to = requireNonBlankAttribute(trans, 'to')

  return {
    id,
    sourceId,
    targetId: to,
    name: trans.getAttribute('name') ?? undefined,
    condition: optionalAttribute(trans, 'condition'),
    g: trans.getAttribute('g') ?? undefined,
    ...readConnectionGeometry(trans),
  }
}

function validateNodeReferences(
  nodes: TbbpmNode[],
  connections: TbbpmConnection[],
  warnings: ParseWarning[]
): void {
  const nodesById = new Map(nodes.map((node) => [node.id, node]))
  connections.forEach((conn, index) => {
    const source = nodesById.get(conn.sourceId)
    const target = nodesById.get(conn.targetId)
    if (!source) {
      warnings.push({
        code: 'INVALID_SOURCE_REF',
        message: `Connection ${index}: source "${conn.sourceId}" not found`,
        location: `Connection ${index}`,
      })
    }
    if (!target) {
      warnings.push({
        code: 'INVALID_TARGET_REF',
        message: `Connection ${index}: target "${conn.targetId}" not found`,
        location: `Connection ${index}`,
      })
    }
    if (source && target && source.parentId !== target.parentId) {
      warnings.push({
        code: 'CROSS_CONTAINER_REF',
        message: `Connection ${index}: transition crosses a container boundary`,
        location: `Connection ${index}`,
      })
    }
  })
}

// ==================== XML 生成 ====================

interface TbbpmGenerationContext {
  indentUnit: string
  childrenByParent: Map<string | undefined, TbbpmNode[]>
  connectionsBySource: Map<string, TbbpmConnection[]>
}

const TRANSITION_ONLY_CHILDREN: ReadonlySet<string> = new Set(['transition'])
const TBBPM_NODE_CHILD_TYPES: Readonly<Record<TbbpmNodeType, ReadonlySet<string>>> = {
  start: TRANSITION_ONLY_CHILDREN,
  end: new Set(),
  autoTask: new Set(['transition', 'action']),
  waitTask: new Set(['output', 'transition']),
  timerTask: TRANSITION_ONLY_CHILDREN,
  scriptTask: new Set(['transition', 'action']),
  exclusive: TRANSITION_ONLY_CHILDREN,
  parallel: TRANSITION_ONLY_CHILDREN,
  inclusive: TRANSITION_ONLY_CHILDREN,
  subBpm: new Set(['transition', ...TBBPM_STRUCTURED_SCOPE_CHILD_NODE_TYPES]),
  bpmCall: new Set(['transition', 'input', 'output']),
  while: new Set(['transition', ...TBBPM_STRUCTURED_SCOPE_CHILD_NODE_TYPES]),
  foreach: new Set(['transition', 'output', ...TBBPM_STRUCTURED_SCOPE_CHILD_NODE_TYPES]),
  continue: TRANSITION_ONLY_CHILDREN,
  break: TRANSITION_ONLY_CHILDREN,
  note: new Set(),
}

export function generateTbbpmXml(
  definition: TbbpmProcessDefinition,
  options: GenerateOptions = {}
): string {
  const { indent = '  ', includeDeclaration = true } = options
  const lines: string[] = []
  const { connections, nodes } = definition
  const vars = definition.variables || []
  validateGeneratedProcessVariables(vars)
  const context = createTbbpmGenerationContext(nodes, connections, indent)

  if (includeDeclaration) {
    lines.push('<?xml version="1.0" encoding="UTF-8"?>')
  }

  const code = definition.code
  const name = definition.name

  const bpmAttrs = [`code="${escapeXml(code)}"`, `name="${escapeXml(name)}"`]
  if (definition.description !== undefined) {
    bpmAttrs.push(`description="${escapeXml(definition.description)}"`)
  }
  lines.push(`<bpm ${bpmAttrs.join(' ')}>`)

  // 生成流程级 var
  vars.forEach((v) => {
    const attrs = [
      `name="${escapeXml(v.name)}"`,
      `dataType="${escapeXml(v.type)}"`,
      `inOutType="${v.inOutType}"`,
    ]
    if (v.description !== undefined) attrs.push(`description="${escapeXml(v.description)}"`)
    if (v.defaultValue !== undefined) {
      attrs.push(`defaultValue="${escapeXml(String(v.defaultValue))}"`)
    }
    lines.push(`${indent}<var ${attrs.join(' ')}/>`)
  })

  const rootNodes = context.childrenByParent.get(undefined) || []
  rootNodes.forEach((node) => {
    lines.push(generateTbbpmNodeXml(node, indent, context))
  })

  lines.push('</bpm>')
  return lines.join('\n')
}

function validateGeneratedProcessVariables(variables: ProcessVariable[]): void {
  variables.forEach((variable) => {
    if (!variable.name.trim()) {
      throw new Error('TBBPM process variable name must not be blank')
    }
    if (variable.name !== variable.name.trim()) {
      throw new Error('TBBPM process variable name must not contain surrounding whitespace')
    }
    requireGeneratedJavaIdentifier(variable.name, 'TBBPM process variable name')
    if (!variable.type.trim()) {
      throw new Error(`TBBPM process variable dataType must not be blank: ${variable.name}`)
    }
    if (variable.type !== variable.type.trim()) {
      throw new Error(
        `TBBPM process variable dataType must not contain surrounding whitespace: ${variable.name}`
      )
    }
    if (
      variable.inOutType !== 'param' &&
      variable.inOutType !== 'return' &&
      variable.inOutType !== 'inner'
    ) {
      throw new Error(
        `TBBPM process variable inOutType must be param, return, or inner: ${variable.name}`
      )
    }
  })
  requireUniqueProcessVariableNames(variables)
}

function createTbbpmGenerationContext(
  nodes: TbbpmNode[],
  connections: TbbpmConnection[],
  indentUnit: string
): TbbpmGenerationContext {
  const nodeById = new Map<string, TbbpmNode>()
  const childrenByParent = new Map<string | undefined, TbbpmNode[]>()
  const connectionsBySource = new Map<string, TbbpmConnection[]>()

  nodes.forEach((node) => {
    const inapplicableProperties = findInapplicableTbbpmNodeProperties(node)
    if (inapplicableProperties.length > 0) {
      throw new Error(
        `TBBPM node ${node.id} of type ${node.type} contains inapplicable properties: ` +
          inapplicableProperties.join(', ')
      )
    }
    if (nodeById.has(node.id)) {
      throw new Error(`TBBPM node ids must be globally unique: ${node.id}`)
    }
    nodeById.set(node.id, node)
    const siblings = childrenByParent.get(node.parentId) || []
    siblings.push(node)
    childrenByParent.set(node.parentId, siblings)
  })

  nodes.forEach((node) => {
    validateTbbpmNodeParent(node, nodeById)
    if (node.parentId) {
      const parent = nodeById.get(node.parentId)!
      if (!getTbbpmChildNodeTypes(parent.type)?.has(node.type)) {
        throw new Error(`Node type ${node.type} is not allowed inside ${parent.type} ${parent.id}`)
      }
    }
  })

  connections.forEach((connection) => {
    const source = nodeById.get(connection.sourceId)
    const target = nodeById.get(connection.targetId)
    if (!source || !target) {
      throw new Error(
        `Transition ${connection.id} references an unknown node: ` +
          `${connection.sourceId} -> ${connection.targetId}`
      )
    }
    if (source.type === 'note' || target.type === 'note') {
      throw new Error(`TBBPM note nodes cannot participate in transitions: ${connection.id}`)
    }
    if (source.parentId !== target.parentId) {
      throw new Error(
        `Transition ${connection.id} crosses a TBBPM container boundary: ` +
          `${connection.sourceId} -> ${connection.targetId}`
      )
    }
    const outgoing = connectionsBySource.get(connection.sourceId) || []
    outgoing.push(connection)
    connectionsBySource.set(connection.sourceId, outgoing)
  })

  return { indentUnit, childrenByParent, connectionsBySource }
}

function validateTbbpmNodeParent(node: TbbpmNode, nodeById: Map<string, TbbpmNode>): void {
  const visited = new Set([node.id])
  let parentId = node.parentId
  while (parentId) {
    if (visited.has(parentId)) {
      throw new Error(`TBBPM container hierarchy contains a cycle at node ${node.id}`)
    }
    visited.add(parentId)
    const parent = nodeById.get(parentId)
    if (!parent) {
      throw new Error(`Node ${node.id} references unknown parent ${parentId}`)
    }
    if (!getTbbpmChildNodeTypes(parent.type)) {
      throw new Error(`Node ${node.id} parent ${parentId} is not a TBBPM container`)
    }
    parentId = parent.parentId
  }
}

type TbbpmNodeXmlGenerator = (
  node: TbbpmNode,
  geometry: string,
  connections: TbbpmConnection[],
  indent: string,
  context: TbbpmGenerationContext
) => string

const TBBPM_NODE_XML_GENERATORS: Partial<Record<TbbpmNodeType, TbbpmNodeXmlGenerator>> = {
  autoTask: generateActionNodeXml,
  scriptTask: generateActionNodeXml,
  waitTask: generateWaitNodeXml,
  timerTask: generateTimerTaskXml,
  bpmCall: generateBpmCallXml,
  subBpm: generateSubBpmXml,
  while: generateLoopXml,
  foreach: generateLoopXml,
  note: generateNoteXml,
}

function generateTbbpmNodeXml(
  node: TbbpmNode,
  indent: string,
  context: TbbpmGenerationContext
): string {
  const geometry = `${node.position.x},${node.position.y},${node.size?.width || 100},${node.size?.height || 80}`
  const connections = context.connectionsBySource.get(node.id) || []
  const generator = TBBPM_NODE_XML_GENERATORS[node.type] ?? generateSimpleNodeXml
  return generator(node, geometry, connections, indent, context)
}

function generateSubBpmXml(
  node: TbbpmNode,
  geometry: string,
  connections: TbbpmConnection[],
  indent: string,
  context: TbbpmGenerationContext
): string {
  const childIndent = indent + context.indentUnit
  const lines = [`${indent}<subBpm ${tbbpmNodeAttributes(node, geometry).join(' ')}>`]
  appendTransitions(lines, connections, childIndent)
  ;(context.childrenByParent.get(node.id) || []).forEach((child) => {
    lines.push(generateTbbpmNodeXml(child, childIndent, context))
  })
  lines.push(`${indent}</subBpm>`)
  return lines.join('\n')
}

function generateActionNodeXml(
  node: TbbpmNode,
  geometry: string,
  connections: TbbpmConnection[],
  indent: string,
  context: TbbpmGenerationContext
): string {
  const properties = node.properties
  const lines: string[] = []
  const childIndent = indent + context.indentUnit
  const nodeAttrs = tbbpmNodeAttributes(node, geometry)

  lines.push(`${indent}<${node.type} ${nodeAttrs.join(' ')}>`)
  appendTransitions(lines, connections, childIndent)

  if (properties.action !== undefined) {
    lines.push(generateActionElementXml(properties.action, childIndent, context.indentUnit))
  }

  lines.push(`${indent}</${node.type}>`)
  return lines.join('\n')
}

function generateWaitNodeXml(
  node: TbbpmNode,
  geometry: string,
  connections: TbbpmConnection[],
  indent: string,
  context: TbbpmGenerationContext
): string {
  const properties = node.properties
  const lines: string[] = []
  const childIndent = indent + context.indentUnit
  const nodeAttrs = tbbpmNodeAttributes(node, geometry)
  if (properties.event !== undefined) {
    nodeAttrs.push(`event="${escapeXml(properties.event)}"`)
  }
  for (const key of WAIT_DEADLINE_PROPERTIES) {
    const value = properties[key]
    if (value !== undefined) nodeAttrs.push(`${key}="${escapeXml(value)}"`)
  }
  if (properties.outcomeVariable !== undefined) {
    nodeAttrs.push(`outcomeVariable="${escapeXml(properties.outcomeVariable)}"`)
  }

  if (properties.resolvedAtVariable !== undefined) {
    nodeAttrs.push(`resolvedAtVariable="${escapeXml(properties.resolvedAtVariable)}"`)
  }
  lines.push(`${indent}<${node.type} ${nodeAttrs.join(' ')}>`)
  for (const output of orderedVariableMappings(properties.waitOutputs)) {
    if (output.direction !== 'output') throw new Error('Wait only accepts output mappings')
    lines.push(generateMappedVariableXml(output, childIndent, undefined, true))
  }
  appendTransitions(lines, connections, childIndent)

  lines.push(`${indent}</${node.type}>`)
  return lines.join('\n')
}

function generateTimerTaskXml(
  node: TbbpmNode,
  geometry: string,
  connections: TbbpmConnection[],
  indent: string,
  context: TbbpmGenerationContext
): string {
  const properties = node.properties
  const scheduleAttributes = [
    ['duration', properties.duration],
    ['durationExpression', properties.durationExpression],
    ['wakeAt', properties.wakeAt],
    ['wakeAtExpression', properties.wakeAtExpression],
  ] as const
  const nodeAttrs = tbbpmNodeAttributes(node, geometry)
  for (const [attribute, value] of scheduleAttributes) {
    if (value !== undefined) nodeAttrs.push(`${attribute}="${escapeXml(value)}"`)
  }
  const childIndent = indent + context.indentUnit
  const lines = [`${indent}<timerTask ${nodeAttrs.join(' ')}>`]
  appendTransitions(lines, connections, childIndent)
  lines.push(`${indent}</timerTask>`)
  return lines.join('\n')
}

function generateBpmCallXml(
  node: TbbpmNode,
  geometry: string,
  connections: TbbpmConnection[],
  indent: string,
  context: TbbpmGenerationContext
): string {
  const properties = node.properties
  const childIndent = indent + context.indentUnit
  const nodeAttrs = tbbpmNodeAttributes(node, geometry)
  if (properties.code !== undefined) nodeAttrs.push(`code="${escapeXml(properties.code)}"`)
  if (properties.classpath !== undefined) {
    nodeAttrs.push(`classpath="${escapeXml(properties.classpath)}"`)
  }
  if (properties.version !== undefined) nodeAttrs.push(`version="${escapeXml(properties.version)}"`)
  const variables = orderedVariableMappings(properties.callMappings)
  const hasChildren = connections.length > 0 || variables.length > 0

  if (!hasChildren) {
    return `${indent}<bpmCall ${nodeAttrs.join(' ')}/>`
  }

  const lines = [`${indent}<bpmCall ${nodeAttrs.join(' ')}>`]
  appendTransitions(lines, connections, childIndent)
  variables.forEach((mapping) => {
    lines.push(generateMappedVariableXml(mapping, childIndent, undefined, true))
  })
  lines.push(`${indent}</bpmCall>`)
  return lines.join('\n')
}

function generateLoopXml(
  node: TbbpmNode,
  geometry: string,
  connections: TbbpmConnection[],
  indent: string,
  context: TbbpmGenerationContext
): string {
  const properties = node.properties
  const childIndent = indent + context.indentUnit
  const nodeAttrs = tbbpmNodeAttributes(node, geometry)
  if (node.type === 'while') {
    if (properties.condition !== undefined) {
      nodeAttrs.push(`condition="${escapeXml(properties.condition)}"`)
    }
    if (properties.index !== undefined) {
      nodeAttrs.push(`index="${escapeXml(properties.index)}"`)
    }
    if (properties.maxIterations !== undefined) {
      if (!Number.isSafeInteger(properties.maxIterations)) {
        throw new Error('while maxIterations must use a safe integer')
      }
      nodeAttrs.push(`maxIterations="${properties.maxIterations}"`)
    }
  } else {
    if (properties.execution !== undefined) {
      if (properties.execution !== 'sequential' && properties.execution !== 'parallel') {
        throw new Error('foreach execution must be sequential or parallel')
      }
      nodeAttrs.push(`execution="${properties.execution}"`)
    }
    const iterationAttributes = [
      ['collection', properties.collection],
      ['item', properties.item],
      ['itemType', properties.itemType],
      ['index', properties.index],
    ] as const
    for (const [attribute, value] of iterationAttributes) {
      if (value !== undefined) nodeAttrs.push(`${attribute}="${escapeXml(value)}"`)
    }
  }
  const lines = [`${indent}<${node.type} ${nodeAttrs.join(' ')}>`]
  if (node.type === 'foreach' && properties.output !== undefined) {
    lines.push(
      `${childIndent}<output target="${escapeXml(properties.output.target)}" source="${escapeXml(properties.output.source)}"/>`
    )
  }
  appendTransitions(lines, connections, childIndent)
  const childNodes = context.childrenByParent.get(node.id) || []
  childNodes.forEach((child) => {
    lines.push(generateTbbpmNodeXml(child, childIndent, context))
  })
  lines.push(`${indent}</${node.type}>`)
  return lines.join('\n')
}

function generateNoteXml(
  node: TbbpmNode,
  geometry: string,
  _connections: TbbpmConnection[],
  indent: string
): string {
  const properties = node.properties
  // Preserve the note name and comment independently for XML round-trip fidelity.
  const nodeAttrs = tbbpmNodeAttributes(node, geometry)
  if (properties.comment !== undefined) nodeAttrs.push(`comment="${escapeXml(properties.comment)}"`)
  return `${indent}<note ${nodeAttrs.join(' ')}/>`
}

function generateSimpleNodeXml(
  node: TbbpmNode,
  geometry: string,
  connections: TbbpmConnection[],
  indent: string,
  context: TbbpmGenerationContext
): string {
  const properties = node.properties
  const nodeAttrs = tbbpmNodeAttributes(node, geometry)
  if ((node.type === 'break' || node.type === 'continue') && properties.condition !== undefined) {
    nodeAttrs.push(`condition="${escapeXml(properties.condition)}"`)
  }
  if (connections.length === 0) {
    return `${indent}<${node.type} ${nodeAttrs.join(' ')}/>`
  }
  const lines = [`${indent}<${node.type} ${nodeAttrs.join(' ')}>`]
  appendTransitions(lines, connections, indent + context.indentUnit)
  lines.push(`${indent}</${node.type}>`)
  return lines.join('\n')
}

function tbbpmNodeAttributes(node: TbbpmNode, geometry: string): string[] {
  const attributes = [
    `id="${escapeXml(node.id)}"`,
    `name="${escapeXml(node.name ?? node.id)}"`,
    `g="${geometry}"`,
  ]
  if (node.documentation !== undefined) {
    attributes.push(`description="${escapeXml(node.documentation)}"`)
  }
  return attributes
}

function appendTransitions(lines: string[], connections: TbbpmConnection[], indent: string): void {
  connections.forEach((conn) => {
    const attrs = [`to="${escapeXml(conn.targetId)}"`]
    if (conn.name !== undefined) attrs.push(`name="${escapeXml(conn.name)}"`)
    if (conn.condition !== undefined) {
      attrs.push(`condition="${escapeXml(conn.condition)}"`)
    }
    if (conn.g !== undefined) attrs.push(`g="${escapeXml(conn.g)}"`)
    const geometry = writeConnectionGeometry(conn)
    lines.push(
      geometry
        ? `${indent}<transition ${attrs.join(' ')}>${geometry}</transition>`
        : `${indent}<transition ${attrs.join(' ')}/>`
    )
  })
}
