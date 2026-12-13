import type { BpmnConnection, BpmnNode, BpmnProcessDefinition } from './flowDefinition'

const XML_NAME_START =
  'A-Z_a-z\\u00C0-\\u00D6\\u00D8-\\u00F6\\u00F8-\\u02FF' +
  '\\u0370-\\u037D\\u037F-\\u1FFF\\u200C-\\u200D\\u2070-\\u218F' +
  '\\u2C00-\\u2FEF\\u3001-\\uD7FF\\uF900-\\uFDCF\\uFDF0-\\uFFFD\\u{10000}-\\u{EFFFF}'
export const XML_NC_NAME = new RegExp(
  // XML 1.0 NameChar explicitly permits individual combining marks after the first character.
  // eslint-disable-next-line no-misleading-character-class
  `^[${XML_NAME_START}][${XML_NAME_START}0-9.\\-\\u00B7\\u0300-\\u036F\\u203F-\\u2040]*$`,
  'u'
)

export function bpmnDocumentIds(flow: BpmnProcessDefinition): string[] {
  const metadata = flow.properties?.definitionAttributes
  const id: unknown =
    metadata && typeof metadata === 'object' ? Reflect.get(metadata, 'id') : undefined
  return typeof id === 'string' && id ? [flow.code, id] : [flow.code]
}

/** Message declarations must share the XML ID namespace with the rest of the model. */
export function bpmnReservedIds(
  nodes: BpmnNode[],
  connections: BpmnConnection[],
  documentIds: string[]
) {
  const ids = new Set(documentIds)
  for (const node of nodes) {
    ids.add(node.id)
    const loopId = node.properties.loopCharacteristics?.id
    if (loopId) ids.add(loopId)
  }
  for (const edge of connections) ids.add(edge.id)
  return ids
}

export function messageIdIssue(flow: BpmnProcessDefinition, id: string) {
  if (!XML_NC_NAME.test(id)) return 'bpmn.invalidId'
  if (bpmnReservedIds(flow.nodes, flow.connections, bpmnDocumentIds(flow)).has(id))
    return 'bpmn.message.idCollision'
}
