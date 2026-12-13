import { toError } from '@/shared/errors'

import type { OutputMapping } from '../types/action'
import { XML_NC_NAME } from '../types/bpmnIdentifiers'
import type {
  LoopCharacteristics,
  MultiInstanceLoopCharacteristics,
  StandardLoopCharacteristics,
} from '../types/bpmnNodeTypes'
import type {
  BpmnConnection,
  BpmnMessageDefinition,
  BpmnNode,
  BpmnNodeType,
  BpmnProcessDefinition,
  ProcessVariable,
} from '../types/flowDefinition'
import { requireGeneratedJavaIdentifier } from '../types/javaIdentifiers'
import { findInapplicableBpmnNodeProperties } from '../types/nodePropertyContracts'
import { WAIT_DEADLINE_PROPERTIES } from '../types/waitDeadline'

import {
  BPMN_ACTION_XML,
  generateActionElementXml,
  generateEffectPolicyXml,
  generateInvocationPolicyXml,
  generateMappedVariableXml,
  orderedVariableMappings,
  parseActionElement,
  parseEffectPolicyElement,
  parseInvocationPolicyElement,
  parseMappedVariableElement,
} from './actionXml'
import { readConnectionGeometry, writeConnectionGeometry } from './connectionGeometry'
import { escapeXml } from './xmlEscaping'
import { requireSupportedXmlText, validateXmlInput } from './xmlInputValidation'
import type { GenerateOptions, ParseResult, ParseWarning } from './xmlTypes'

const BPMN_NS = 'http://www.omg.org/spec/BPMN/20100524/MODEL'
const BPMNDI_NS = 'http://www.omg.org/spec/BPMN/20100524/DI'
const DC_NS = 'http://www.omg.org/spec/DD/20100524/DC'
const DI_NS = 'http://www.omg.org/spec/DD/20100524/DI'
const CF_NS = 'http://www.compileflow.org'
const XSI_NS = 'http://www.w3.org/2001/XMLSchema-instance'
const XMLNS_NS = 'http://www.w3.org/2000/xmlns/'
const COMPILEFLOW_JAVA_EXPRESSION_LANGUAGE = 'urn:compileflow:java'
const ROOT_CONTAINER = ''

const BPMN_TEXT_ELEMENT_NAMES = new Set([
  'documentation',
  'script',
  'conditionExpression',
  'loopCondition',
  'incoming',
  'outgoing',
])

const SUPPORTED_NODE_NAMES = [
  'startEvent',
  'endEvent',
  'serviceTask',
  'scriptTask',
  'receiveTask',
  'exclusiveGateway',
  'parallelGateway',
  'inclusiveGateway',
  'callActivity',
  'subProcess',
] as const

type SupportedNodeName = (typeof SUPPORTED_NODE_NAMES)[number]

const NODE_TYPE_BY_NAME: Record<SupportedNodeName, BpmnNodeType> = {
  startEvent: 'bpmn:StartEvent',
  endEvent: 'bpmn:EndEvent',
  serviceTask: 'bpmn:ServiceTask',
  scriptTask: 'bpmn:ScriptTask',
  receiveTask: 'bpmn:ReceiveTask',
  exclusiveGateway: 'bpmn:ExclusiveGateway',
  parallelGateway: 'bpmn:ParallelGateway',
  inclusiveGateway: 'bpmn:InclusiveGateway',
  callActivity: 'bpmn:CallActivity',
  subProcess: 'bpmn:SubProcess',
}

const NODE_NAME_BY_TYPE = Object.fromEntries(
  Object.entries(NODE_TYPE_BY_NAME).map(([name, type]) => [type, name])
) as Record<BpmnNodeType, SupportedNodeName>

const NODE_EXTENSION_NAMES: Partial<Record<BpmnNodeType, readonly string[]>> = {
  'bpmn:ServiceTask': ['action'],
  'bpmn:ScriptTask': ['input', 'output', 'invocationPolicy', 'effectPolicy'],
  'bpmn:CallActivity': ['input', 'output'],
  'bpmn:ReceiveTask': ['output'],
}

interface NodeGeometry {
  x: number
  y: number
  width: number
  height: number
}

export function parseBpmnXml(xml: string): ParseResult<BpmnProcessDefinition> {
  const warnings: ParseWarning[] = []
  const validationResult = validateXmlInput(xml)
  if (!validationResult.success) {
    return {
      success: false,
      error: validationResult.error,
      warnings: validationResult.warnings,
    }
  }
  if (typeof validationResult.data !== 'string') {
    return failure('PARSE_ERROR', 'Validated BPMN XML is missing')
  }

  try {
    const document = new DOMParser().parseFromString(validationResult.data, 'text/xml')
    const parseError = document.querySelector('parsererror')
    if (parseError) {
      return failure('PARSE_ERROR', `Failed to parse XML: ${parseError.textContent || ''}`)
    }

    const definitions = document.documentElement
    if (definitions.localName !== 'definitions' || definitions.namespaceURI !== BPMN_NS) {
      return failure(
        'INVALID_ROOT',
        `Invalid BPMN XML: root element must be {${BPMN_NS}}definitions`
      )
    }
    requireSupportedXmlText(
      definitions,
      (element) =>
        (element.namespaceURI === BPMN_NS && BPMN_TEXT_ELEMENT_NAMES.has(element.localName)) ||
        (element.namespaceURI === CF_NS && element.localName === 'code')
    )
    requireOnlyAttributes(
      definitions,
      [
        'id',
        'name',
        'targetNamespace',
        'exporter',
        'exporterVersion',
        'typeLanguage',
        'expressionLanguage',
      ],
      [{ namespace: XSI_NS, localName: 'schemaLocation' }]
    )
    validateDefinitionsChildren(definitions)
    validateUniqueIds(definitions)

    const processes = directChildrenNamed(definitions, BPMN_NS, 'process')
    if (processes.length !== 1) {
      return failure(
        'INVALID_PROCESS_COUNT',
        `CompileFlow BPMN requires exactly one process, received ${processes.length}`
      )
    }
    const process = processes[0]
    validateProcessChildren(process)
    if (!xmlBooleanAttribute(process, 'isExecutable', false)) {
      throw new Error('BPMN process must declare isExecutable="true"')
    }

    const processId = requiredAttribute(process, 'id')
    const targetNamespace = requiredAttribute(definitions, 'targetNamespace')
    const { geometry, waypoints } = parseDiagram(definitions, processId)
    const nodes = parseNodes(process, geometry)
    const connections = parseConnections(
      process,
      waypoints,
      new Map(nodes.map((node) => [node.id, node]))
    )
    const messages = parseMessages(definitions)
    validateDiagramReferences(geometry, waypoints, nodes, connections)
    validateContainerHierarchy(nodes, new Map(nodes.map((node) => [node.id, node])))
    validateConnectionContainers(nodes, connections)
    validateDeclaredSequenceFlows(process)

    const flow: BpmnProcessDefinition = {
      id: processId,
      code: processId,
      name: optionalAttribute(process, 'name') ?? processId,
      description: directChildText(process, BPMN_NS, 'documentation'),
      type: 'BPMN',
      namespace: targetNamespace,
      nodes,
      connections,
      variables: parseProcessVariables(process),
      messages,
      properties: { definitionAttributes: readDefinitionAttributes(definitions) },
    }
    return {
      success: true,
      data: flow,
      warnings: warnings.length > 0 ? warnings : undefined,
    }
  } catch (error) {
    return failure('UNSUPPORTED_BPMN', toError(error).message, error)
  }
}

const DEFINITION_METADATA = [
  'id',
  'name',
  'exporter',
  'exporterVersion',
  'typeLanguage',
  'expressionLanguage',
  'xsi:schemaLocation',
] as const

function readDefinitionAttributes(definitions: Element): Record<string, string> {
  const attributes: Record<string, string> = {}
  for (const name of DEFINITION_METADATA) {
    const value =
      name === 'xsi:schemaLocation'
        ? definitions.getAttributeNS(XSI_NS, 'schemaLocation')
        : definitions.getAttribute(name)
    if (value !== null) attributes[name] = value
  }
  return attributes
}

function definitionAttributes(definition: BpmnProcessDefinition): Record<string, string> {
  const raw = definition.properties?.definitionAttributes
  if (!raw || typeof raw !== 'object') return {}
  const attributes: Record<string, string> = {}
  for (const name of DEFINITION_METADATA) {
    const value: unknown = Reflect.get(raw, name)
    if (typeof value === 'string') attributes[name] = value
  }
  return attributes
}

function appendDefinitionMetadata(
  lines: string[],
  metadata: Record<string, string>,
  indent: string
): void {
  for (const [name, value] of Object.entries(metadata)) {
    if (name !== 'id') lines.push(`${indent}${name}="${escapeXml(value)}"`)
  }
}

function validateDefinitionsChildren(definitions: Element): void {
  directChildren(definitions).forEach((child) => {
    const supported =
      (child.namespaceURI === BPMN_NS &&
        (child.localName === 'process' || child.localName === 'message')) ||
      (child.namespaceURI === BPMNDI_NS && child.localName === 'BPMNDiagram')
    if (!supported) {
      throw new Error(
        `Unsupported BPMN definitions child {${child.namespaceURI || ''}}${child.localName}`
      )
    }
  })
}

function validateProcessChildren(process: Element): void {
  requireOnlyAttributes(process, ['id', 'name', 'isExecutable'])
  requireAtMostOneDirectChild(process, BPMN_NS, 'documentation')
  requireAtMostOneDirectChild(process, BPMN_NS, 'extensionElements')
  directChildren(process).forEach((child) => {
    if (child.namespaceURI !== BPMN_NS) {
      throw new Error(
        `Unsupported process child namespace for ${child.tagName}: ${child.namespaceURI || ''}`
      )
    }
    const supported =
      child.localName === 'documentation' ||
      child.localName === 'extensionElements' ||
      child.localName === 'sequenceFlow' ||
      isSupportedNodeName(child.localName)
    if (!supported) {
      throw new Error(
        `Workbench cannot safely edit BPMN element <${child.tagName}>; use a supported node or callActivity`
      )
    }
  })
}

function hasExplicitDescendantGeometry(
  container: Element,
  geometry: ReadonlyMap<string, NodeGeometry>
): boolean {
  return Array.from(container.getElementsByTagNameNS(BPMN_NS, '*')).some((element) =>
    geometry.has(element.getAttribute('id') ?? '')
  )
}

function parseNodes(
  container: Element,
  geometry: Map<string, NodeGeometry>,
  parent?: BpmnNode
): BpmnNode[] {
  const nodesByElement = new Map<Element, BpmnNode[]>()
  const elements = directChildren(container).filter(
    (element): element is Element & { localName: SupportedNodeName } =>
      element.namespaceURI === BPMN_NS && isSupportedNodeName(element.localName)
  )
  // Inferred containers with DI descendants may grow left or up. Reserve their
  // complete bounds before placing movable siblings, while retaining XML order.
  const anchoredContainers = new Set(
    elements.filter(
      (element) =>
        element.localName === 'subProcess' &&
        !geometry.has(requiredAttribute(element, 'id')) &&
        hasExplicitDescendantGeometry(element, geometry)
    )
  )
  const layoutOrder = [
    ...anchoredContainers,
    ...elements.filter((element) => !anchoredContainers.has(element)),
  ]
  const fallbackY = parent ? parent.position.y + 60 : 80
  let fallbackX = elements.reduce(
    (right, element) => {
      const dimensions = geometry.get(requiredAttribute(element, 'id'))
      return dimensions ? Math.max(right, dimensions.x + dimensions.width + 80) : right
    },
    parent ? parent.position.x + 40 : 80
  )

  layoutOrder.forEach((element) => {
    const id = requiredAttribute(element, 'id')
    const type = NODE_TYPE_BY_NAME[element.localName]
    const explicitGeometry = geometry.get(id)
    const dimensions = explicitGeometry || { ...defaultGeometry(type), x: fallbackX, y: fallbackY }

    const node = parseNode(element, dimensions, parent?.id)
    const nodes = [node]
    if (node.type === 'bpmn:SubProcess') {
      const children = parseNodes(element, geometry, node)
      if (!explicitGeometry) {
        // Canvas positions are absolute. Enclose children without moving explicit
        // DI, then reserve the inferred container before placing its next sibling.
        for (const child of children) {
          const size = child.size ?? defaultGeometry(child.type)
          const right = Math.max(
            dimensions.x + dimensions.width,
            child.position.x + size.width + 40
          )
          const bottom = Math.max(
            dimensions.y + dimensions.height,
            child.position.y + size.height + 40
          )
          dimensions.x = Math.min(dimensions.x, child.position.x - 40)
          dimensions.y = Math.min(dimensions.y, child.position.y - 60)
          dimensions.width = right - dimensions.x
          dimensions.height = bottom - dimensions.y
        }
        node.position = { x: dimensions.x, y: dimensions.y }
        node.size = { width: dimensions.width, height: dimensions.height }
      }
      nodes.push(...children)
    }
    nodesByElement.set(element, nodes)
    if (!explicitGeometry) fallbackX = dimensions.x + dimensions.width + 80
  })
  return elements.flatMap((element) => nodesByElement.get(element)!)
}

function parseNode(
  element: Element & { localName: SupportedNodeName },
  dimensions: NodeGeometry,
  parentId?: string
): BpmnNode {
  const id = requiredAttribute(element, 'id')
  const type = NODE_TYPE_BY_NAME[element.localName]
  validateNodeAttributes(element)
  validateNodeChildren(element)

  const properties: BpmnNode['properties'] = {}
  parseNodeSpecificAttributes(element, type, properties)
  parseNodeExtensions(element, type, properties)
  const loopCharacteristics = parseLoopCharacteristics(element)
  if (loopCharacteristics) properties.loopCharacteristics = loopCharacteristics
  if (type === 'bpmn:ScriptTask') {
    properties.scriptFormat = optionalAttribute(element, 'scriptFormat') || ''
    const script = directChildrenNamed(element, BPMN_NS, 'script')[0]
    if (script) validateTextElement(script)
    properties.script = script?.textContent || ''
  }

  return {
    id,
    parentId,
    type,
    name: optionalAttribute(element, 'name'),
    documentation: directChildText(element, BPMN_NS, 'documentation'),
    position: { x: dimensions.x, y: dimensions.y },
    size: { width: dimensions.width, height: dimensions.height },
    properties,
    metadata: {
      editable: true,
      deletable: type !== 'bpmn:StartEvent',
    },
  }
}

function validateNodeAttributes(element: Element): void {
  const common = ['id', 'name']
  switch (element.localName) {
    case 'startEvent':
      requireOnlyAttributes(element, [...common, 'isInterrupting'])
      break
    case 'scriptTask':
      requireOnlyAttributes(
        element,
        [...common, 'scriptFormat'],
        [{ namespace: CF_NS, localName: 'execution' }]
      )
      break
    case 'receiveTask':
      requireOnlyAttributes(
        element,
        [...common, 'messageRef', 'implementation', 'operationRef'],
        [...WAIT_DEADLINE_PROPERTIES, 'outcomeVariable', 'resolvedAtVariable'].map((localName) => ({
          namespace: CF_NS,
          localName,
        }))
      )
      break
    case 'callActivity':
      requireOnlyAttributes(
        element,
        [...common, 'calledElement'],
        [
          { namespace: CF_NS, localName: 'classpath' },
          { namespace: CF_NS, localName: 'version' },
        ]
      )
      break
    case 'subProcess':
      requireOnlyAttributes(element, [...common, 'triggeredByEvent'])
      break
    case 'exclusiveGateway':
    case 'inclusiveGateway':
      requireOnlyAttributes(element, [...common, 'default', 'gatewayDirection'])
      break
    case 'parallelGateway':
      requireOnlyAttributes(element, [...common, 'gatewayDirection'])
      break
    default:
      requireOnlyAttributes(element, common)
  }
}

function validateNodeChildren(element: Element): void {
  const common = new Set(['documentation', 'extensionElements', 'incoming', 'outgoing'])
  if (isActivityName(element.localName)) {
    common.add('standardLoopCharacteristics')
    common.add('multiInstanceLoopCharacteristics')
  }
  if (element.localName === 'scriptTask') common.add('script')
  if (element.localName === 'subProcess') {
    common.add('sequenceFlow')
    SUPPORTED_NODE_NAMES.forEach((name) => common.add(name))
  }

  requireAtMostOneDirectChild(element, BPMN_NS, 'documentation')
  requireAtMostOneDirectChild(element, BPMN_NS, 'extensionElements')
  requireAtMostOneDirectChild(element, BPMN_NS, 'standardLoopCharacteristics')
  requireAtMostOneDirectChild(element, BPMN_NS, 'multiInstanceLoopCharacteristics')
  if (element.localName === 'scriptTask') {
    requireAtMostOneDirectChild(element, BPMN_NS, 'script')
  }

  directChildren(element).forEach((child) => {
    if (child.namespaceURI !== BPMN_NS || !common.has(child.localName)) {
      throw new Error(`Unsupported child <${child.tagName}> on BPMN ${element.localName}`)
    }
    if (child.localName === 'incoming' || child.localName === 'outgoing') {
      validateTextElement(child)
    }
  })
}

function parseNodeSpecificAttributes(
  element: Element,
  type: BpmnNodeType,
  properties: BpmnNode['properties']
): void {
  if (type.endsWith('Gateway')) {
    const direction = optionalAttribute(element, 'gatewayDirection')
    if (
      direction !== undefined &&
      !['Unspecified', 'Converging', 'Diverging', 'Mixed'].includes(direction)
    ) {
      throw new Error(`Unsupported BPMN gatewayDirection: ${direction}`)
    }
    properties.gatewayDirection = direction as BpmnNode['properties']['gatewayDirection']
  }
  switch (type) {
    case 'bpmn:StartEvent':
      parseStartEventAttributes(element)
      break
    case 'bpmn:ExclusiveGateway':
    case 'bpmn:InclusiveGateway':
      properties.default = optionalAttribute(element, 'default')
      break
    case 'bpmn:ReceiveTask':
      parseReceiveTaskAttributes(element, properties)
      break
    case 'bpmn:CallActivity':
      parseCallActivityAttributes(element, properties)
      break
    case 'bpmn:ScriptTask':
      parseScriptTaskAttributes(element, properties)
      break
    case 'bpmn:SubProcess':
      parseSubProcessAttributes(element)
  }
}

function parseScriptTaskAttributes(element: Element, properties: BpmnNode['properties']): void {
  const execution = namespacedAttribute(element, CF_NS, 'execution')
  if (execution !== undefined && execution !== 'replayable' && execution !== 'effect') {
    throw new Error('BPMN scriptTask cf:execution must be replayable or effect')
  }
  properties.execution = execution
}

function parseStartEventAttributes(element: Element): void {
  if (
    element.hasAttribute('isInterrupting') &&
    !xmlBooleanAttribute(element, 'isInterrupting', true)
  ) {
    throw new Error(
      'Non-interrupting start events require an event subprocess, which CompileFlow does not support'
    )
  }
}

function parseReceiveTaskAttributes(element: Element, properties: BpmnNode['properties']): void {
  const messageRef = optionalAttribute(element, 'messageRef')
  properties.messageRef =
    messageRef === undefined ? undefined : localBpmnReference(element, messageRef, 'messageRef')
  properties.outcomeVariable = namespacedAttribute(element, CF_NS, 'outcomeVariable')
  properties.resolvedAtVariable = namespacedAttribute(element, CF_NS, 'resolvedAtVariable')
  for (const key of WAIT_DEADLINE_PROPERTIES) {
    properties[key] = element.hasAttributeNS(CF_NS, key)
      ? element.getAttributeNS(CF_NS, key)!
      : undefined
  }
  if (element.hasAttribute('implementation') || element.hasAttribute('operationRef')) {
    throw new Error(
      'BPMN receiveTask implementation and operationRef are not supported. ProcessTrigger.on takes the task id and the referenced message.name'
    )
  }
}

/** Unprefixed references name local ids; qualified references must address this definitions namespace. */
function localBpmnReference(element: Element, value: string, name: string): string {
  const parts = value.replace(/^[\t\r\n ]+|[\t\r\n ]+$/g, '').split(':')
  if (parts.length > 2 || parts.some((part) => !XML_NC_NAME.test(part))) {
    throw new Error(`BPMN ${name} must be a QName: ${value}`)
  }
  if (parts.length === 2) {
    const namespace = element.lookupNamespaceURI(parts[0])
    if (!namespace) throw new Error(`BPMN ${name} uses an unbound namespace prefix: ${parts[0]}`)
    if (namespace !== element.ownerDocument.documentElement.getAttribute('targetNamespace')) {
      throw new Error(`BPMN ${name} must reference the definitions targetNamespace: ${value}`)
    }
  }
  return parts[parts.length - 1]
}

function appendSequenceFlowReference(
  index: Map<string, string[]>,
  nodeId: string,
  flowId: string
): void {
  const existing = index.get(nodeId)
  if (existing) existing.push(flowId)
  else index.set(nodeId, [flowId])
}

function indexDeclaredSequenceFlows(container: Element) {
  // Index only this container's edges, retaining XML declaration order for
  // exclusive priority. Each endpoint is read once instead of per node.
  const incomingByNode = new Map<string, string[]>()
  const outgoingByNode = new Map<string, string[]>()
  for (const flow of directChildrenNamed(container, BPMN_NS, 'sequenceFlow')) {
    const id = requiredAttribute(flow, 'id')
    appendSequenceFlowReference(incomingByNode, requiredAttribute(flow, 'targetRef'), id)
    appendSequenceFlowReference(outgoingByNode, requiredAttribute(flow, 'sourceRef'), id)
  }
  return { incomingByNode, outgoingByNode }
}

function validateDeclaredSequenceFlows(container: Element): void {
  const { incomingByNode, outgoingByNode } = indexDeclaredSequenceFlows(container)
  for (const node of directChildren(container)) {
    if (node.namespaceURI !== BPMN_NS || !isSupportedNodeName(node.localName)) continue
    for (const direction of ['incoming', 'outgoing'] as const) {
      const references = directChildrenNamed(node, BPMN_NS, direction)
      if (references.length === 0) continue
      const declared = references.map((reference) =>
        localBpmnReference(reference, reference.textContent ?? '', direction)
      )
      const index = direction === 'incoming' ? incomingByNode : outgoingByNode
      const actual = index.get(requiredAttribute(node, 'id')) ?? []
      const ids = new Set(actual)
      if (
        new Set(declared).size !== declared.length ||
        declared.length !== actual.length ||
        declared.some((id) => !ids.has(id))
      ) {
        throw new Error(
          `BPMN ${direction} references must match exactly the node's sequenceFlow endpoints without duplicates, id=${node.getAttribute('id')}`
        )
      }
      if (
        node.localName === 'exclusiveGateway' &&
        direction === 'outgoing' &&
        declared.some((id, index) => id !== actual[index])
      ) {
        throw new Error(
          `BPMN exclusiveGateway outgoing order must match sequenceFlow declaration order, id=${node.getAttribute('id')}, outgoing=[${declared.join(', ')}], sequenceFlow=[${actual.join(', ')}]`
        )
      }
    }
    if (node.localName === 'subProcess') validateDeclaredSequenceFlows(node)
  }
}

function parseCallActivityAttributes(element: Element, properties: BpmnNode['properties']): void {
  const calledElement = optionalAttribute(element, 'calledElement')
  properties.calledElement = calledElement
    ? localBpmnReference(element, requiredText(calledElement, 'calledElement'), 'calledElement')
    : calledElement
  properties.classpath = namespacedAttribute(element, CF_NS, 'classpath')
  properties.version = namespacedAttribute(element, CF_NS, 'version')
}

function parseSubProcessAttributes(element: Element): void {
  if (
    element.hasAttribute('triggeredByEvent') &&
    xmlBooleanAttribute(element, 'triggeredByEvent', false)
  ) {
    throw new Error('Event subprocesses are not supported')
  }
}

function parseNodeExtensions(
  element: Element,
  type: BpmnNodeType,
  properties: BpmnNode['properties']
): void {
  const extensions = extensionChildren(element)
  assertAllowedExtensions(element, extensions, new Set(NODE_EXTENSION_NAMES[type] || []))
  parseServiceActionExtension(element, extensions, properties)
  parseMappedVariableExtensions(type, extensions, properties)
  parseScriptTaskPolicies(type, element, extensions, properties)
}

function parseScriptTaskPolicies(
  type: BpmnNodeType,
  owner: Element,
  extensions: Element[],
  properties: BpmnNode['properties']
): void {
  if (type !== 'bpmn:ScriptTask') return
  const invocationPolicy = singleExtension(extensions, 'invocationPolicy', owner.localName)
  const effectPolicy = singleExtension(extensions, 'effectPolicy', owner.localName)
  if (invocationPolicy) {
    properties.invocationPolicy = parseInvocationPolicyElement(invocationPolicy)
  }
  if (effectPolicy) {
    properties.effectPolicy = parseEffectPolicyElement(effectPolicy, BPMN_ACTION_XML)
  }
}

function parseServiceActionExtension(
  owner: Element,
  extensions: Element[],
  properties: BpmnNode['properties']
): void {
  const action = singleExtension(extensions, 'action', owner.localName)
  if (action) {
    properties.action = parseActionElement(action, BPMN_ACTION_XML)
  }
}

function parseMappedVariableExtensions(
  type: BpmnNodeType,
  extensions: Element[],
  properties: BpmnNode['properties']
): void {
  if (type === 'bpmn:ReceiveTask') {
    const outputs = extensions.filter((extension) => extension.localName === 'output')
    if (outputs.length > 0)
      properties.waitOutputs = outputs.map(
        (extension) => parseMappedVariableElement(extension, BPMN_ACTION_XML, true) as OutputMapping
      )
    return
  }
  if (type !== 'bpmn:ScriptTask' && type !== 'bpmn:CallActivity') return
  properties.mappings = extensions
    .filter((extension) => extension.localName === 'input' || extension.localName === 'output')
    .map((extension) =>
      parseMappedVariableElement(extension, BPMN_ACTION_XML, type === 'bpmn:CallActivity')
    )
}

function singleExtension(
  extensions: Element[],
  name: string,
  ownerName: string
): Element | undefined {
  const matches = extensions.filter((extension) => extension.localName === name)
  if (matches.length > 1) {
    throw new Error(`BPMN ${ownerName} must declare at most one cf:${name}`)
  }
  return matches[0]
}

function parseProcessVariables(process: Element): ProcessVariable[] {
  const extensions = extensionChildren(process)
  assertAllowedExtensions(process, extensions, new Set(['var']))
  const names = new Set<string>()
  return extensions.map((element) => {
    requireOnlyAttributes(element, ['name', 'description', 'dataType', 'defaultValue', 'inOutType'])
    if (element.children.length > 0) throw new Error('cf:var must not contain child elements')
    const name = requiredAttribute(element, 'name')
    requireGeneratedJavaIdentifier(name, 'BPMN process variable name')
    if (names.has(name)) throw new Error(`Duplicate BPMN process variable name: ${name}`)
    names.add(name)
    const inOutType = requiredAttribute(element, 'inOutType')
    if (inOutType !== 'param' && inOutType !== 'return' && inOutType !== 'inner') {
      throw new Error(`Invalid BPMN process variable direction: ${inOutType}`)
    }
    return {
      name,
      type: requiredAttribute(element, 'dataType'),
      description: optionalAttribute(element, 'description'),
      defaultValue: element.hasAttribute('defaultValue')
        ? (element.getAttribute('defaultValue') ?? undefined)
        : undefined,
      inOutType,
    }
  })
}

function parseMessages(definitions: Element): BpmnMessageDefinition[] {
  const ids = new Set<string>()
  return directChildrenNamed(definitions, BPMN_NS, 'message').map((message) => {
    requireOnlyAttributes(message, ['id', 'name'])
    if (message.children.length > 0) throw new Error('BPMN message must not contain child elements')
    const id = requiredAttribute(message, 'id')
    const name = requiredAttribute(message, 'name')
    if (ids.has(id)) throw new Error(`Duplicate BPMN message id: ${id}`)
    ids.add(id)
    return { id, name }
  })
}

function extensionChildren(element: Element): Element[] {
  const containers = directChildrenNamed(element, BPMN_NS, 'extensionElements')
  if (containers.length > 1) {
    throw new Error(`BPMN ${element.localName} must contain at most one extensionElements`)
  }
  const container = containers[0]
  if (!container) return []
  requireOnlyAttributes(container, [])
  return directChildren(container).map((extension) => {
    if (extension.namespaceURI !== CF_NS) {
      throw new Error(
        `Unsupported BPMN extension namespace on ${element.localName}: ${extension.namespaceURI || ''}`
      )
    }
    return extension
  })
}

function assertAllowedExtensions(
  owner: Element,
  extensions: Element[],
  allowed: ReadonlySet<string>
): void {
  extensions.forEach((extension) => {
    if (!allowed.has(extension.localName)) {
      throw new Error(`Unsupported cf:${extension.localName} extension on BPMN ${owner.localName}`)
    }
  })
}

function parseLoopCharacteristics(element: Element): LoopCharacteristics | undefined {
  const multi = directChildrenNamed(element, BPMN_NS, 'multiInstanceLoopCharacteristics')
  const standard = directChildrenNamed(element, BPMN_NS, 'standardLoopCharacteristics')
  if (multi.length + standard.length > 1) {
    throw new Error(`BPMN ${element.localName} must declare at most one loop characteristic`)
  }
  if (multi[0]) return parseMultiInstanceLoop(multi[0])
  if (standard[0]) return parseStandardLoop(standard[0])
  return undefined
}

function parseMultiInstanceLoop(loop: Element): MultiInstanceLoopCharacteristics {
  requireOnlyAttributes(
    loop,
    ['id', 'isSequential'],
    [
      { namespace: CF_NS, localName: 'collection' },
      { namespace: CF_NS, localName: 'item' },
      { namespace: CF_NS, localName: 'itemType' },
      { namespace: CF_NS, localName: 'index' },
      { namespace: CF_NS, localName: 'target' },
      { namespace: CF_NS, localName: 'source' },
    ]
  )
  if (loop.children.length > 0) {
    throw new Error('BPMN multiInstanceLoopCharacteristics must not contain child elements')
  }
  const parsed: MultiInstanceLoopCharacteristics = {
    id: optionalAttribute(loop, 'id'),
    type: 'multiInstance',
    isSequential: xmlBooleanAttribute(loop, 'isSequential', false),
    collection: namespacedAttribute(loop, CF_NS, 'collection') || '',
    item: namespacedAttribute(loop, CF_NS, 'item') || '',
    itemType: namespacedAttribute(loop, CF_NS, 'itemType'),
    index: namespacedAttribute(loop, CF_NS, 'index'),
    target: namespacedAttribute(loop, CF_NS, 'target'),
    source: namespacedAttribute(loop, CF_NS, 'source'),
  }
  return parsed
}

function parseStandardLoop(loop: Element): StandardLoopCharacteristics {
  requireOnlyAttributes(loop, ['id', 'testBefore', 'loopMaximum'])
  const conditions = directChildrenNamed(loop, BPMN_NS, 'loopCondition')
  if (conditions.length > 1) {
    throw new Error('BPMN standardLoopCharacteristics must contain at most one loopCondition')
  }
  directChildren(loop).forEach((child) => {
    if (child.namespaceURI !== BPMN_NS || child.localName !== 'loopCondition') {
      throw new Error(`Unsupported child <${child.tagName}> on BPMN standardLoopCharacteristics`)
    }
  })
  if (conditions[0]) validateLoopCondition(conditions[0])

  const maximum = optionalAttribute(loop, 'loopMaximum')
  const parsed: StandardLoopCharacteristics = {
    id: optionalAttribute(loop, 'id'),
    type: 'standard',
    testBefore: xmlBooleanAttribute(loop, 'testBefore', false),
    loopMaximum: maximum === undefined ? undefined : parseLoopMaximum(maximum),
    loopCondition: conditions[0] ? (conditions[0].textContent ?? '') : undefined,
  }
  return parsed
}

function parseLoopMaximum(value: string): number {
  if (!/^[+-]?\d+$/.test(value)) {
    throw new Error('BPMN standard loopMaximum must use integer syntax')
  }
  const maximum = Number(value)
  if (!Number.isSafeInteger(maximum)) {
    throw new Error('BPMN standard loopMaximum must use a safe integer')
  }
  return maximum
}

function validateLoopCondition(condition: Element): void {
  validateJavaFormalExpression(condition, 'loopCondition')
}

function parseConnections(
  container: Element,
  waypointMap: Map<string, Array<{ x: number; y: number }>>,
  nodesById: ReadonlyMap<string, BpmnNode>
): BpmnConnection[] {
  const containerId =
    container.localName === 'subProcess' ? requiredAttribute(container, 'id') : undefined
  const connections: BpmnConnection[] = directChildrenNamed(container, BPMN_NS, 'sequenceFlow').map(
    (element) => {
      requireOnlyAttributes(element, ['id', 'name', 'sourceRef', 'targetRef', 'isImmediate'])
      const id = requiredAttribute(element, 'id')
      const condition = directChildrenNamed(element, BPMN_NS, 'conditionExpression')
      if (condition.length > 1) {
        throw new Error(`BPMN sequenceFlow ${id} must contain at most one conditionExpression`)
      }
      directChildren(element).forEach((child) => {
        if (child.namespaceURI !== BPMN_NS || child.localName !== 'conditionExpression') {
          throw new Error(`Unsupported child <${child.tagName}> on BPMN sequenceFlow`)
        }
      })
      if (condition[0]) validateConditionExpression(condition[0])
      const body = condition[0] ? (condition[0].textContent ?? '') : undefined
      if (element.hasAttribute('isImmediate')) {
        if (!xmlBooleanAttribute(element, 'isImmediate', true)) {
          throw new Error(`Executable BPMN sequenceFlow ${id} cannot declare isImmediate="false"`)
        }
      }
      const points = waypointMap.get(id)
      const sourceId = requiredAttribute(element, 'sourceRef')
      const targetId = requiredAttribute(element, 'targetRef')
      validateDeclaredConnectionContainer(
        id,
        containerId,
        nodesById.get(sourceId),
        nodesById.get(targetId)
      )
      const editorGeometry = readConnectionGeometry(element)
      if (!points && editorGeometry.waypoints !== undefined) {
        throw new Error(
          'BPMN edge waypoints require BPMNDI; workbench-edge may only supplement ports'
        )
      }
      return {
        id,
        sourceId,
        targetId,
        name: optionalAttribute(element, 'name'),
        condition: body,
        ...(points
          ? {
              sourcePort:
                inferConnectionPort(requiredMapValue(nodesById, sourceId), points[0]) ??
                editorGeometry.sourcePort,
              targetPort:
                inferConnectionPort(
                  requiredMapValue(nodesById, targetId),
                  points[points.length - 1]
                ) ?? editorGeometry.targetPort,
              waypoints: points.slice(1, -1),
            }
          : { sourcePort: editorGeometry.sourcePort, targetPort: editorGeometry.targetPort }),
      }
    }
  )
  directChildrenNamed(container, BPMN_NS, 'subProcess').forEach((subProcess) => {
    connections.push(...parseConnections(subProcess, waypointMap, nodesById))
  })
  return connections
}

function validateDeclaredConnectionContainer(
  id: string,
  containerId: string | undefined,
  source: BpmnNode | undefined,
  target: BpmnNode | undefined
): void {
  // Unresolved endpoints retain the dedicated reference diagnostics below.
  if (!source || !target) return
  if (source.parentId !== target.parentId) {
    throw new Error(`BPMN sequenceFlow ${id} crosses process container boundaries`)
  }
  if (source.parentId !== containerId) {
    throw new Error(`BPMN sequenceFlow ${id} is declared outside its endpoints container`)
  }
}

/** The editable diagram consists of node bounds and connection waypoints. */
function parseDiagram(
  definitions: Element,
  processId: string
): {
  geometry: Map<string, NodeGeometry>
  waypoints: Map<string, Array<{ x: number; y: number }>>
} {
  const geometry = new Map<string, NodeGeometry>()
  const waypoints = new Map<string, Array<{ x: number; y: number }>>()
  const diagrams = directChildrenNamed(definitions, BPMNDI_NS, 'BPMNDiagram')
  if (diagrams.length > 1) throw new Error('BPMN supports at most one editable diagram')
  const diagram = diagrams[0]
  if (!diagram) return { geometry, waypoints }
  requireOnlyAttributes(diagram, ['id'])
  const children = directChildren(diagram)
  const plane = children[0]
  if (
    children.length !== 1 ||
    !plane ||
    plane.namespaceURI !== BPMNDI_NS ||
    plane.localName !== 'BPMNPlane'
  ) {
    throw new Error('BPMN diagram must contain exactly one BPMNPlane')
  }
  requireOnlyAttributes(plane, ['id', 'bpmnElement'])
  if (requiredAttribute(plane, 'bpmnElement') !== processId) {
    throw new Error('BPMN plane must reference the editable process')
  }
  for (const element of directChildren(plane)) {
    if (
      element.namespaceURI !== BPMNDI_NS ||
      (element.localName !== 'BPMNShape' && element.localName !== 'BPMNEdge')
    ) {
      throw new Error(`Unsupported BPMN plane child: ${element.tagName}`)
    }
    requireOnlyAttributes(element, ['id', 'bpmnElement'])
    const reference = requiredAttribute(element, 'bpmnElement')
    if (element.localName === 'BPMNShape') {
      if (geometry.has(reference)) throw new Error(`Duplicate BPMN shape reference: ${reference}`)
      geometry.set(reference, parseShapeBounds(element))
    } else {
      if (waypoints.has(reference)) throw new Error(`Duplicate BPMN edge reference: ${reference}`)
      waypoints.set(reference, parseEdgeWaypoints(element))
    }
  }
  return { geometry, waypoints }
}

function parseShapeBounds(shape: Element): NodeGeometry {
  const children = directChildren(shape)
  const bounds = children[0]
  if (
    children.length !== 1 ||
    !bounds ||
    bounds.namespaceURI !== DC_NS ||
    bounds.localName !== 'Bounds'
  ) {
    throw new Error('BPMN shape must contain exactly one dc:Bounds')
  }
  requireOnlyAttributes(bounds, ['x', 'y', 'width', 'height'])
  if (bounds.children.length > 0) throw new Error('BPMN bounds must not contain children')
  const dimensions = {
    x: finiteNumberAttribute(bounds, 'x'),
    y: finiteNumberAttribute(bounds, 'y'),
    width: finiteNumberAttribute(bounds, 'width'),
    height: finiteNumberAttribute(bounds, 'height'),
  }
  if (dimensions.width <= 0 || dimensions.height <= 0) {
    throw new Error('BPMN bounds must have positive width and height')
  }
  return dimensions
}

function parseEdgeWaypoints(edge: Element): Array<{ x: number; y: number }> {
  const points = directChildren(edge)
  if (points.length < 2) throw new Error('BPMN edge must contain at least two di:waypoint elements')
  return points.map((point) => {
    if (point.namespaceURI !== DI_NS || point.localName !== 'waypoint') {
      throw new Error('BPMN edge supports only di:waypoint elements')
    }
    requireOnlyAttributes(point, ['x', 'y'])
    if (point.children.length > 0) throw new Error('BPMN waypoint must not contain children')
    return { x: finiteNumberAttribute(point, 'x'), y: finiteNumberAttribute(point, 'y') }
  })
}

function validateDiagramReferences(
  geometry: ReadonlyMap<string, NodeGeometry>,
  waypoints: ReadonlyMap<string, Array<{ x: number; y: number }>>,
  nodes: BpmnNode[],
  connections: BpmnConnection[]
): void {
  const nodeIds = new Set(nodes.map((node) => node.id))
  const connectionIds = new Set(connections.map((connection) => connection.id))
  for (const id of geometry.keys()) {
    if (!nodeIds.has(id)) throw new Error(`BPMN shape references unknown node: ${id}`)
  }
  for (const id of waypoints.keys()) {
    if (!connectionIds.has(id)) throw new Error(`BPMN edge references unknown sequence flow: ${id}`)
  }
}

export function generateBpmnXml(
  definition: BpmnProcessDefinition,
  options: GenerateOptions = {}
): string {
  const { indent = '  ', includeDeclaration = true } = options
  const processId = requiredText(definition.code, 'BPMN process id')
  const metadata = definitionAttributes(definition)
  const { connections, nodes } = definition
  const messages = resolveMessages(definition.messages || [])
  const occupiedIds = validateGeneratedGraph(processId, metadata.id, nodes, connections, messages)
  const definitionsId = metadata.id || allocateGeneratedId(`Definitions_${processId}`, occupiedIds)
  const nodesByContainer = groupNodesByContainer(nodes)
  const connectionGroups = groupConnections(nodes, connections)

  const lines: string[] = []
  if (includeDeclaration) {
    lines.push('<?xml version="1.0" encoding="UTF-8"?>')
  }
  lines.push('<bpmn:definitions')
  lines.push(`${indent}xmlns:bpmn="${BPMN_NS}"`)
  lines.push(`${indent}xmlns:bpmndi="${BPMNDI_NS}"`)
  lines.push(`${indent}xmlns:dc="${DC_NS}"`)
  lines.push(`${indent}xmlns:di="${DI_NS}"`)
  lines.push(`${indent}xmlns:cf="${CF_NS}"`)
  lines.push(`${indent}xmlns:xsi="${XSI_NS}"`)
  lines.push(`${indent}targetNamespace="${escapeXml(definition.namespace ?? CF_NS)}"`)
  appendDefinitionMetadata(lines, metadata, indent)
  lines.push(`${indent}id="${escapeXml(definitionsId)}">`)

  messages.forEach((message) => {
    lines.push(
      `${indent}<bpmn:message id="${escapeXml(message.id)}" name="${escapeXml(message.name)}"/>`
    )
  })

  const processAttributes = [
    `id="${escapeXml(processId)}"`,
    `name="${escapeXml(definition.name)}"`,
    'isExecutable="true"',
  ]
  lines.push(`${indent}<bpmn:process ${processAttributes.join(' ')}>`)
  if (definition.description !== undefined) {
    lines.push(
      `${indent}${indent}<bpmn:documentation>${escapeXml(definition.description)}</bpmn:documentation>`
    )
  }
  appendProcessVariables(lines, definition.variables || [], indent.repeat(2), indent)
  ;(nodesByContainer.get(ROOT_CONTAINER) || []).forEach((node) =>
    lines.push(
      generateBpmnNodeXml(node, indent.repeat(2), indent, nodesByContainer, connectionGroups)
    )
  )
  ;(connectionGroups.byContainer.get(ROOT_CONTAINER) || []).forEach((connection) => {
    lines.push(generateBpmnConnectionXml(connection, indent.repeat(2)))
  })
  lines.push(`${indent}</bpmn:process>`)

  const diagramId = allocateGeneratedId(`BPMNDiagram_${processId}`, occupiedIds)
  const planeId = allocateGeneratedId(`BPMNPlane_${processId}`, occupiedIds)
  lines.push(`${indent}<bpmndi:BPMNDiagram id="${escapeXml(diagramId)}">`)
  lines.push(
    `${indent}${indent}<bpmndi:BPMNPlane id="${escapeXml(planeId)}" bpmnElement="${escapeXml(processId)}">`
  )
  nodes.forEach((node) => {
    const shapeId = allocateGeneratedId(`BPMNShape_${node.id}`, occupiedIds)
    lines.push(generateBpmnShapeXml(node, indent.repeat(3), shapeId))
  })
  const nodesById = new Map(nodes.map((node) => [node.id, node]))
  connections.forEach((connection) => {
    const edgeId = allocateGeneratedId(`BPMNEdge_${connection.id}`, occupiedIds)
    lines.push(generateBpmnEdgeXml(connection, indent.repeat(3), nodesById, edgeId))
  })
  lines.push(`${indent}${indent}</bpmndi:BPMNPlane>`)
  lines.push(`${indent}</bpmndi:BPMNDiagram>`)
  lines.push('</bpmn:definitions>')
  return lines.join('\n')
}

function appendProcessVariables(
  lines: string[],
  variables: ProcessVariable[],
  childIndent: string,
  indentUnit: string
): void {
  if (variables.length === 0) return
  const names = new Set<string>()
  lines.push(`${childIndent}<bpmn:extensionElements>`)
  variables.forEach((variable) => {
    const name = requiredText(variable.name, 'BPMN process variable name')
    requireGeneratedJavaIdentifier(name, 'BPMN process variable name')
    if (names.has(name)) throw new Error(`Duplicate BPMN process variable name: ${name}`)
    names.add(name)
    const direction = variable.inOutType
    if (direction !== 'param' && direction !== 'return' && direction !== 'inner') {
      throw new Error(`Invalid BPMN process variable direction: ${direction}`)
    }
    const attributes = [
      `name="${escapeXml(name)}"`,
      `dataType="${escapeXml(requiredText(variable.type, `data type for ${name}`))}"`,
      `inOutType="${direction}"`,
    ]
    if (variable.defaultValue !== undefined) {
      attributes.push(`defaultValue="${escapeXml(String(variable.defaultValue))}"`)
    }
    if (variable.description !== undefined) {
      attributes.push(`description="${escapeXml(variable.description)}"`)
    }
    lines.push(`${childIndent}${indentUnit}<cf:var ${attributes.join(' ')}/>`)
  })
  lines.push(`${childIndent}</bpmn:extensionElements>`)
}

function generateBpmnNodeXml(
  node: BpmnNode,
  indent: string,
  indentUnit: string,
  nodesByContainer: ReadonlyMap<string, BpmnNode[]>,
  connectionGroups: ReturnType<typeof groupConnections>
): string {
  const elementName = NODE_NAME_BY_TYPE[node.type]
  if (!elementName) throw new Error(`Unsupported Workbench BPMN node type: ${node.type}`)
  const attributes = [`id="${escapeXml(requiredText(node.id, 'BPMN node id'))}"`]
  if (node.name !== undefined) attributes.push(`name="${escapeXml(node.name)}"`)
  appendNodeAttributes(attributes, node)

  const childLines: string[] = []
  if (node.documentation !== undefined) {
    childLines.push(
      `${indent}${indentUnit}<bpmn:documentation>${escapeXml(node.documentation)}</bpmn:documentation>`
    )
  }
  appendNodeExtensions(childLines, node, indent + indentUnit, indentUnit)
  if (node.type === 'bpmn:ExclusiveGateway') {
    const outgoing = connectionGroups.bySource.get(node.id)
    if (outgoing && outgoing.length > 1) {
      for (const edge of outgoing) {
        childLines.push(
          `${indent}${indentUnit}<bpmn:outgoing>${escapeXml(edge.id)}</bpmn:outgoing>`
        )
      }
    }
  }
  if (node.properties.loopCharacteristics !== undefined) {
    childLines.push(
      generateLoopCharacteristicsXml(node.properties.loopCharacteristics, indent + indentUnit)
    )
  }
  appendScriptTaskCode(childLines, node, indent + indentUnit)
  if (node.type === 'bpmn:SubProcess') {
    ;(nodesByContainer.get(node.id) || []).forEach((child) => {
      childLines.push(
        generateBpmnNodeXml(
          child,
          indent + indentUnit,
          indentUnit,
          nodesByContainer,
          connectionGroups
        )
      )
    })
    ;(connectionGroups.byContainer.get(node.id) || []).forEach((connection) => {
      childLines.push(generateBpmnConnectionXml(connection, indent + indentUnit))
    })
  }

  if (childLines.length === 0) {
    return `${indent}<bpmn:${elementName} ${attributes.join(' ')}/>`
  }
  return [
    `${indent}<bpmn:${elementName} ${attributes.join(' ')}>`,
    ...childLines,
    `${indent}</bpmn:${elementName}>`,
  ].join('\n')
}

function appendScriptTaskCode(lines: string[], node: BpmnNode, indent: string): void {
  if (node.type !== 'bpmn:ScriptTask' || node.properties.script === undefined) return
  const script = node.properties.script
  if (typeof script !== 'string') throw new Error('BPMN script must be a string')
  if (script) lines.push(`${indent}<bpmn:script>${escapeXml(script)}</bpmn:script>`)
}

function appendNodeAttributes(attributes: string[], node: BpmnNode): void {
  const properties = node.properties
  if (node.type.endsWith('Gateway')) {
    appendOptionalAttribute(attributes, 'gatewayDirection', properties.gatewayDirection)
  }
  if (
    (node.type === 'bpmn:ExclusiveGateway' || node.type === 'bpmn:InclusiveGateway') &&
    properties.default !== undefined
  ) {
    appendOptionalAttribute(attributes, 'default', properties.default)
  }
  if (node.type === 'bpmn:ScriptTask') {
    appendOptionalAttribute(
      attributes,
      'scriptFormat',
      properties.scriptFormat === undefined ? '' : properties.scriptFormat
    )
    if (properties.execution !== undefined) {
      if (properties.execution !== 'replayable' && properties.execution !== 'effect') {
        throw new Error('BPMN scriptTask cf:execution must be replayable or effect')
      }
      attributes.push(`cf:execution="${properties.execution}"`)
    }
  }
  if (node.type === 'bpmn:ReceiveTask') {
    appendOptionalAttribute(attributes, 'messageRef', properties.messageRef)
    WAIT_DEADLINE_PROPERTIES.forEach((key) =>
      appendOptionalAttribute(attributes, `cf:${key}`, properties[key])
    )
    appendOptionalAttribute(attributes, 'cf:outcomeVariable', properties.outcomeVariable)
    appendOptionalAttribute(attributes, 'cf:resolvedAtVariable', properties.resolvedAtVariable)
  }
  if (node.type === 'bpmn:CallActivity') {
    if (properties.calledElement && !XML_NC_NAME.test(properties.calledElement)) {
      throw new Error(`BPMN calledElement must be a local XML NCName: ${properties.calledElement}`)
    }
    appendOptionalAttribute(attributes, 'calledElement', properties.calledElement)
    appendOptionalAttribute(attributes, 'cf:classpath', properties.classpath)
    appendOptionalAttribute(attributes, 'cf:version', properties.version)
  }
}

function appendNodeExtensions(
  lines: string[],
  node: BpmnNode,
  indent: string,
  indentUnit: string
): void {
  const extensions: string[] = []
  const extensionIndent = indent + indentUnit
  appendServiceAction(extensions, node, extensionIndent, indentUnit)
  appendMappedVariables(extensions, node, extensionIndent)
  appendScriptTaskPolicies(extensions, node, extensionIndent, indentUnit)
  if (extensions.length === 0) return
  lines.push(`${indent}<bpmn:extensionElements>`)
  lines.push(...extensions)
  lines.push(`${indent}</bpmn:extensionElements>`)
}

function appendScriptTaskPolicies(
  extensions: string[],
  node: BpmnNode,
  indent: string,
  indentUnit: string
): void {
  if (node.type !== 'bpmn:ScriptTask') return
  if (node.properties.invocationPolicy !== undefined) {
    extensions.push(
      generateInvocationPolicyXml(node.properties.invocationPolicy, indent, BPMN_ACTION_XML)
    )
  }
  if (node.properties.effectPolicy !== undefined) {
    extensions.push(
      generateEffectPolicyXml(node.properties.effectPolicy, indent, indentUnit, BPMN_ACTION_XML)
    )
  }
}

function appendServiceAction(
  extensions: string[],
  node: BpmnNode,
  indent: string,
  indentUnit: string
): void {
  if (node.type !== 'bpmn:ServiceTask' || node.properties.action === undefined) return
  extensions.push(
    generateActionElementXml(node.properties.action, indent, indentUnit, BPMN_ACTION_XML)
  )
}

function appendMappedVariables(extensions: string[], node: BpmnNode, indent: string): void {
  if (node.type === 'bpmn:ReceiveTask') {
    for (const output of orderedVariableMappings(node.properties.waitOutputs)) {
      if (output.direction !== 'output') throw new Error('Wait only accepts output mappings')
      extensions.push(generateMappedVariableXml(output, indent, BPMN_ACTION_XML, true))
    }
    return
  }
  if (node.type !== 'bpmn:ScriptTask' && node.type !== 'bpmn:CallActivity') return
  const mappings = orderedVariableMappings(node.properties.mappings)
  for (const mapping of mappings) {
    extensions.push(
      generateMappedVariableXml(mapping, indent, BPMN_ACTION_XML, node.type === 'bpmn:CallActivity')
    )
  }
}

function generateLoopCharacteristicsXml(loop: LoopCharacteristics, indent: string): string {
  if (loop.type === 'multiInstance') return generateMultiInstanceLoopXml(loop, indent)
  if (loop.type === 'standard') return generateStandardLoopXml(loop, indent)
  throw new Error('Unsupported BPMN loop characteristic')
}

function requireSupportedLoopProperties(
  loop: LoopCharacteristics,
  allowedProperties: readonly string[]
): void {
  const allowed = new Set(['type', 'id', ...allowedProperties])
  const unsupported = Object.entries(loop)
    .filter(([name, value]) => value !== undefined && !allowed.has(name))
    .map(([name]) => name)
  if (unsupported.length > 0) {
    throw new Error(
      `BPMN ${loop.type} loop contains unsupported properties: ${unsupported.join(', ')}`
    )
  }
}

function generateMultiInstanceLoopXml(
  loop: MultiInstanceLoopCharacteristics,
  indent: string
): string {
  requireSupportedLoopProperties(loop, [
    'isSequential',
    'collection',
    'item',
    'itemType',
    'index',
    'target',
    'source',
  ])
  if (typeof loop.isSequential !== 'boolean') {
    throw new Error('BPMN multi-instance isSequential must be a boolean')
  }
  const attributes = [
    `isSequential="${loop.isSequential}"`,
    `cf:collection="${escapeXml(loop.collection)}"`,
    `cf:item="${escapeXml(loop.item)}"`,
  ]
  appendOptionalAttribute(attributes, 'id', loop.id)
  appendOptionalAttribute(attributes, 'cf:itemType', loop.itemType)
  appendOptionalAttribute(attributes, 'cf:index', loop.index)
  appendOptionalAttribute(attributes, 'cf:target', loop.target)
  appendOptionalAttribute(attributes, 'cf:source', loop.source)
  return `${indent}<bpmn:multiInstanceLoopCharacteristics ${attributes.join(' ')}/>`
}

function generateStandardLoopXml(loop: StandardLoopCharacteristics, indent: string): string {
  requireSupportedLoopProperties(loop, ['testBefore', 'loopMaximum', 'loopCondition'])
  const loopCondition = loop.loopCondition
  if (loop.loopMaximum !== undefined && !Number.isSafeInteger(loop.loopMaximum)) {
    throw new Error('BPMN standard loopMaximum must use a safe integer')
  }
  const attributes: string[] = []
  appendOptionalAttribute(attributes, 'id', loop.id)
  if (loop.testBefore !== undefined) {
    if (typeof loop.testBefore !== 'boolean') {
      throw new Error('BPMN standard loop testBefore must be a boolean')
    }
    attributes.push(`testBefore="${loop.testBefore}"`)
  }
  appendOptionalAttribute(attributes, 'loopMaximum', loop.loopMaximum, 'number')
  const suffix = attributes.length ? ` ${attributes.join(' ')}` : ''
  if (loopCondition === undefined) {
    return `${indent}<bpmn:standardLoopCharacteristics${suffix}/>`
  }
  return [
    `${indent}<bpmn:standardLoopCharacteristics${suffix}>`,
    `${indent}  <bpmn:loopCondition xsi:type="bpmn:tFormalExpression" language="java">${escapeXml(loopCondition)}</bpmn:loopCondition>`,
    `${indent}</bpmn:standardLoopCharacteristics>`,
  ].join('\n')
}

function generateBpmnConnectionXml(connection: BpmnConnection, indent: string): string {
  const attributes = [
    `id="${escapeXml(requiredText(connection.id, 'sequenceFlow id'))}"`,
    `sourceRef="${escapeXml(requiredText(connection.sourceId, 'sequenceFlow sourceRef'))}"`,
    `targetRef="${escapeXml(requiredText(connection.targetId, 'sequenceFlow targetRef'))}"`,
  ]
  if (connection.name !== undefined) attributes.push(`name="${escapeXml(connection.name)}"`)
  const condition = connection.condition
  // BPMNDI owns endpoints and bends. PI retains only ports that DI cannot express by name.
  const geometry = writeConnectionGeometry({ ...connection, waypoints: undefined })
  if (condition === undefined && !geometry) {
    return `${indent}<bpmn:sequenceFlow ${attributes.join(' ')}/>`
  }
  return [
    `${indent}<bpmn:sequenceFlow ${attributes.join(' ')}>`,
    ...(geometry ? [`${indent}  ${geometry}`] : []),
    ...(condition !== undefined
      ? [
          `${indent}  <bpmn:conditionExpression xsi:type="bpmn:tFormalExpression" language="java">${escapeXml(condition)}</bpmn:conditionExpression>`,
        ]
      : []),
    `${indent}</bpmn:sequenceFlow>`,
  ].join('\n')
}

function generateBpmnShapeXml(node: BpmnNode, indent: string, shapeId: string): string {
  const geometry = {
    ...defaultGeometry(node.type),
    ...node.position,
    ...node.size,
  }
  return [
    `${indent}<bpmndi:BPMNShape id="${escapeXml(shapeId)}" bpmnElement="${escapeXml(node.id)}">`,
    `${indent}  <dc:Bounds x="${geometry.x}" y="${geometry.y}" width="${geometry.width}" height="${geometry.height}"/>`,
    `${indent}</bpmndi:BPMNShape>`,
  ].join('\n')
}

/** DI includes endpoints; editor geometry stores only bends and named node ports. */
function inferConnectionPort(node: BpmnNode, point: { x: number; y: number }): string | undefined {
  const { width, height } = { ...defaultGeometry(node.type), ...node.size }
  const center = nodeCenter(node)
  const dx = point.x - center.x
  const dy = point.y - center.y
  if (dx === 0 && dy === 0) return undefined
  return Math.abs(dx) / width >= Math.abs(dy) / height
    ? dx < 0
      ? 'left'
      : 'right'
    : dy < 0
      ? 'top'
      : 'bottom'
}

function generateBpmnEdgeXml(
  connection: BpmnConnection,
  indent: string,
  nodesById: ReadonlyMap<string, BpmnNode>,
  edgeId: string
): string {
  const configured = connection.waypoints
  const endpoint = (id: string, port?: string) => {
    const node = requiredMapValue(nodesById, id)
    const { width, height } = { ...defaultGeometry(node.type), ...node.size }
    const { x, y } = node.position
    // Keep endpoints on their named side even for imported bounds smaller than the usual inset.
    const insetX = Math.min(6, width / 4)
    const insetY = Math.min(6, height / 4)
    switch (port) {
      case 'top':
        return { x: x + width / 2, y: y + insetY }
      case 'bottom':
        return { x: x + width / 2, y: y + height - insetY }
      case 'left':
        return { x: x + insetX, y: y + height / 2 }
      case 'right':
        return { x: x + width - insetX, y: y + height / 2 }
      default:
        return nodeCenter(node)
    }
  }
  const points = [
    endpoint(connection.sourceId, connection.sourcePort),
    ...(configured ?? []),
    endpoint(connection.targetId, connection.targetPort),
  ]
  return [
    `${indent}<bpmndi:BPMNEdge id="${escapeXml(edgeId)}" bpmnElement="${escapeXml(connection.id)}">`,
    ...points.map((point) => `${indent}  <di:waypoint x="${point.x}" y="${point.y}"/>`),
    `${indent}</bpmndi:BPMNEdge>`,
  ].join('\n')
}

function resolveMessages(configured: BpmnMessageDefinition[]): BpmnMessageDefinition[] {
  const messages = new Map<string, BpmnMessageDefinition>()
  configured.forEach((message) => {
    const id = requiredText(message.id, 'BPMN message id')
    if (messages.has(id)) throw new Error(`Duplicate BPMN message id: ${id}`)
    messages.set(id, {
      id,
      name: requiredText(message.name, `BPMN message ${id} name`),
    })
  })
  return Array.from(messages.values())
}

function validateGeneratedGraph(
  processId: string,
  definitionsId: string | undefined,
  nodes: BpmnNode[],
  connections: BpmnConnection[],
  messages: BpmnMessageDefinition[]
): Set<string> {
  const ids = new Set<string>()
  if (definitionsId) addUniqueId(ids, requiredText(definitionsId, 'definitions id'))
  addUniqueId(ids, processId)
  messages.forEach((message) => addUniqueId(ids, message.id))
  const nodesById = new Map<string, BpmnNode>()
  nodes.forEach((node) => {
    const inapplicableProperties = findInapplicableBpmnNodeProperties(node)
    if (inapplicableProperties.length > 0) {
      throw new Error(
        `BPMN node ${node.id} of type ${node.type} contains inapplicable properties: ` +
          inapplicableProperties.join(', ')
      )
    }
    if (!NODE_NAME_BY_TYPE[node.type]) {
      throw new Error(`Unsupported Workbench BPMN node type: ${node.type}`)
    }
    const nodeId = requiredText(node.id, 'BPMN node id')
    addUniqueId(ids, nodeId)
    const loopId = node.properties.loopCharacteristics?.id
    if (loopId !== undefined) addUniqueId(ids, requiredText(loopId, 'BPMN loop id'))
    nodesById.set(nodeId, node)
  })
  validateContainerHierarchy(nodes, nodesById)
  connections.forEach((connection) => {
    addUniqueId(ids, requiredText(connection.id, 'BPMN sequenceFlow id'))
  })
  validateConnectionContainers(nodes, connections)
  return ids
}

function validateConnectionContainers(nodes: BpmnNode[], connections: BpmnConnection[]): void {
  const nodesById = new Map(nodes.map((node) => [node.id, node]))
  connections.forEach((connection) => {
    const source = nodesById.get(connection.sourceId)
    const target = nodesById.get(connection.targetId)
    if (!source) {
      throw new Error(
        `BPMN sequenceFlow ${connection.id} references unknown source ${connection.sourceId}`
      )
    }
    if (!target) {
      throw new Error(
        `BPMN sequenceFlow ${connection.id} references unknown target ${connection.targetId}`
      )
    }
    if (source.parentId !== target.parentId) {
      throw new Error(`BPMN sequenceFlow ${connection.id} crosses process container boundaries`)
    }
  })
}

function validateContainerHierarchy(
  nodes: BpmnNode[],
  nodesById: ReadonlyMap<string, BpmnNode>
): void {
  nodes.forEach((node) => {
    if (!node.parentId) return
    const parent = nodesById.get(node.parentId)
    if (!parent) {
      throw new Error(`BPMN node ${node.id} references unknown parent ${node.parentId}`)
    }
    if (parent.type !== 'bpmn:SubProcess') {
      throw new Error(`BPMN node ${node.id} parent ${node.parentId} is not a subProcess`)
    }
    const ancestors = new Set([node.id])
    let parentId: string | undefined = node.parentId
    while (parentId) {
      if (ancestors.has(parentId)) {
        throw new Error(`BPMN subprocess hierarchy contains a cycle at node ${node.id}`)
      }
      ancestors.add(parentId)
      parentId = nodesById.get(parentId)?.parentId
    }
  })
}

function groupNodesByContainer(nodes: BpmnNode[]): Map<string, BpmnNode[]> {
  const grouped = new Map<string, BpmnNode[]>()
  nodes.forEach((node) => {
    const key = node.parentId || ROOT_CONTAINER
    const children = grouped.get(key) || []
    children.push(node)
    grouped.set(key, children)
  })
  return grouped
}

function groupConnections(nodes: BpmnNode[], connections: BpmnConnection[]) {
  const nodesById = new Map(nodes.map((node) => [node.id, node]))
  const byContainer = new Map<string, BpmnConnection[]>()
  const bySource = new Map<string, BpmnConnection[]>()
  connections.forEach((connection) => {
    const source = requiredMapValue(nodesById, connection.sourceId)
    const key = source.parentId || ROOT_CONTAINER
    const localConnections = byContainer.get(key) || []
    localConnections.push(connection)
    byContainer.set(key, localConnections)
    const outgoing = bySource.get(source.id) || []
    outgoing.push(connection)
    bySource.set(source.id, outgoing)
  })
  return { byContainer, bySource }
}

function validateUniqueIds(definitions: Element): void {
  const ids = new Set<string>()
  for (const element of [definitions, ...Array.from(definitions.getElementsByTagName('*'))]) {
    if (element.hasAttribute('id')) addUniqueId(ids, requiredAttribute(element, 'id'))
  }
}

// XML IDs share one document-wide namespace, including generated diagram metadata.
function allocateGeneratedId(base: string, occupiedIds: Set<string>): string {
  let id = base
  for (let suffix = 1; occupiedIds.has(id); suffix += 1) {
    id = `${base}_${suffix}`
  }
  occupiedIds.add(id)
  return id
}

function addUniqueId(ids: Set<string>, id: string): void {
  if (!XML_NC_NAME.test(id)) throw new Error(`BPMN id must be an XML NCName: ${id}`)
  if (ids.has(id)) throw new Error(`Duplicate BPMN id: ${id}`)
  ids.add(id)
}

function defaultGeometry(type: BpmnNodeType): NodeGeometry {
  if (type === 'bpmn:StartEvent' || type === 'bpmn:EndEvent') {
    return { x: 100, y: 100, width: 36, height: 36 }
  }
  if (isGatewayType(type)) return { x: 100, y: 100, width: 50, height: 50 }
  if (type === 'bpmn:CallActivity') {
    return { x: 100, y: 100, width: 140, height: 100 }
  }
  if (type === 'bpmn:SubProcess') {
    return { x: 100, y: 100, width: 320, height: 220 }
  }
  return { x: 100, y: 100, width: 100, height: 80 }
}

function nodeCenter(node: BpmnNode): { x: number; y: number } {
  const geometry = { ...defaultGeometry(node.type), ...node.position, ...node.size }
  return {
    x: geometry.x + geometry.width / 2,
    y: geometry.y + geometry.height / 2,
  }
}

function isSupportedNodeName(name: string): name is SupportedNodeName {
  return (SUPPORTED_NODE_NAMES as readonly string[]).includes(name)
}

function isActivityName(name: string): boolean {
  return (
    name === 'serviceTask' ||
    name === 'scriptTask' ||
    name === 'receiveTask' ||
    name === 'callActivity' ||
    name === 'subProcess'
  )
}

function isGatewayType(type: BpmnNodeType): boolean {
  return (
    type === 'bpmn:ExclusiveGateway' ||
    type === 'bpmn:ParallelGateway' ||
    type === 'bpmn:InclusiveGateway'
  )
}

function directChildren(element: Element): Element[] {
  return Array.from(element.children)
}

function directChildrenNamed(element: Element, namespace: string, localName: string): Element[] {
  return directChildren(element).filter(
    (child) => child.namespaceURI === namespace && child.localName === localName
  )
}

function directChildText(
  element: Element,
  namespace: string,
  localName: string
): string | undefined {
  const child = directChildrenNamed(element, namespace, localName)[0]
  if (!child) return undefined
  validateTextElement(child)
  return child.textContent ?? ''
}

function validateTextElement(element: Element): void {
  requireOnlyAttributes(element, [])
  if (element.children.length > 0) {
    throw new Error(`BPMN ${element.localName} must contain text only`)
  }
}

interface QualifiedAttribute {
  namespace: string
  localName: string
}

function requireOnlyAttributes(
  element: Element,
  allowedNames: string[],
  allowedQualified: QualifiedAttribute[] = []
): void {
  const allowed = new Set(allowedNames)
  const qualified = new Set(
    allowedQualified.map(({ namespace, localName }) => `${namespace}\u0000${localName}`)
  )
  Array.from(element.attributes).forEach((attribute) => {
    if (attribute.namespaceURI === XMLNS_NS) return
    const supported = attribute.namespaceURI
      ? qualified.has(`${attribute.namespaceURI}\u0000${attribute.localName}`)
      : allowed.has(attribute.localName)
    if (!supported) {
      throw new Error(`Unsupported attribute "${attribute.name}" on BPMN ${element.localName}`)
    }
  })
}

function requireAtMostOneDirectChild(element: Element, namespace: string, localName: string): void {
  if (directChildrenNamed(element, namespace, localName).length > 1) {
    throw new Error(`BPMN ${element.localName} must contain at most one ${localName}`)
  }
}

function validateConditionExpression(element: Element): void {
  validateJavaFormalExpression(element, 'conditionExpression')
}

function validateJavaFormalExpression(element: Element, elementName: string): void {
  requireOnlyAttributes(element, ['language'], [{ namespace: XSI_NS, localName: 'type' }])
  if (element.children.length > 0) {
    throw new Error(`BPMN ${elementName} must not contain child elements`)
  }
  const language = optionalAttribute(element, 'language')
  if (language !== undefined && language !== 'java') {
    throw new Error(`BPMN ${elementName} language must be 'java': ${language}`)
  }
  if (language === undefined && !inheritsJavaExpressionLanguage(element)) {
    throw new Error(
      `BPMN ${elementName} must declare language="java" or definitions expressionLanguage="${COMPILEFLOW_JAVA_EXPRESSION_LANGUAGE}"`
    )
  }
  const type = namespacedAttribute(element, XSI_NS, 'type')
  if (language !== undefined && type === undefined) {
    throw new Error(`BPMN ${elementName} language requires xsi:type="tFormalExpression"`)
  }
  if (type !== undefined) {
    const parts = type.replace(/^[\t\r\n ]+|[\t\r\n ]+$/g, '').split(':')
    const prefix = parts.length === 2 ? parts[0] : null
    if (
      parts.length > 2 ||
      prefix === '' ||
      parts[parts.length - 1] !== 'tFormalExpression' ||
      element.lookupNamespaceURI(prefix) !== BPMN_NS
    ) {
      throw new Error(
        `BPMN ${elementName} xsi:type must resolve to BPMN tFormalExpression: ${type}`
      )
    }
  }
}

function inheritsJavaExpressionLanguage(element: Element): boolean {
  return (
    element.ownerDocument?.documentElement.getAttribute('expressionLanguage') ===
    COMPILEFLOW_JAVA_EXPRESSION_LANGUAGE
  )
}

function requiredAttribute(element: Element, name: string): string {
  return requiredText(element.getAttribute(name) || '', `${element.tagName}@${name}`)
}

function optionalAttribute(element: Element, name: string): string | undefined {
  const value = element.getAttribute(name)
  return value === null ? undefined : value
}

function requiredText(value: string, label: string): string {
  if (!value.trim()) throw new Error(`${label} must not be blank`)
  if (value !== value.trim()) throw new Error(`${label} must not contain surrounding whitespace`)
  return value
}

function xmlBooleanAttribute(element: Element, name: string, defaultValue: boolean): boolean {
  const value = element.getAttribute(name)
  if (value === null) return defaultValue
  if (value === 'true' || value === '1') return true
  if (value === 'false' || value === '0') return false
  throw new Error(`Invalid ${name}: expected true, false, 1, or 0; received ${value}`)
}

function namespacedAttribute(
  element: Element,
  namespace: string,
  localName: string
): string | undefined {
  const value = element.getAttributeNS(namespace, localName)
  return value === null ? undefined : value
}

function finiteNumberAttribute(element: Element, name: string): number {
  const raw = requiredAttribute(element, name)
  const value = Number(raw)
  if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/.test(raw) || !Number.isFinite(value)) {
    throw new Error(`Invalid finite number for ${element.tagName}@${name}: ${raw}`)
  }
  return value
}

function appendOptionalAttribute(
  attributes: string[],
  name: string,
  value: unknown,
  expectedType: 'string' | 'number' = 'string'
): void {
  if (value === undefined) return
  if (typeof value !== expectedType) {
    throw new Error(`BPMN ${name} must be a ${expectedType}`)
  }
  attributes.push(`${name}="${escapeXml(String(value))}"`)
}

function requiredMapValue<K, V>(map: ReadonlyMap<K, V>, key: K): V {
  const value = map.get(key)
  if (value === undefined) throw new Error(`Missing BPMN node geometry for ${String(key)}`)
  return value
}

function failure(
  code: string,
  message: string,
  details?: unknown
): ParseResult<BpmnProcessDefinition> {
  return {
    success: false,
    error: { code, message, details },
  }
}
