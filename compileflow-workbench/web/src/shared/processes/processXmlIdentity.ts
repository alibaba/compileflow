import type { ProcessModelType } from '@/shared/contracts'

const BPMN_MODEL_NAMESPACE = 'http://www.omg.org/spec/BPMN/20100524/MODEL'
const BPMN_DI_NAMESPACE = 'http://www.omg.org/spec/BPMN/20100524/DI'

/** Rewrites only the owning process and references to its original identity. */
export function withProcessXmlIdentity(
  xml: string,
  type: ProcessModelType,
  code: string,
  name: string
): string {
  const document = new DOMParser().parseFromString(xml, 'application/xml')
  if (document.doctype || document.getElementsByTagName('parsererror').length) {
    throw new Error('Invalid process XML')
  }
  const root = document.documentElement
  const process = owningProcess(root, type)
  const identityAttribute = type === 'BPMN' ? 'id' : 'code'
  const oldId = process.getAttribute(identityAttribute)
  if (!oldId?.trim()) {
    throw new Error('Invalid process XML')
  }
  process.setAttribute(identityAttribute, code)
  process.setAttribute('name', name)
  if (type === 'BPMN') {
    const targetNamespace = root.getAttribute('targetNamespace')
    renameProcessReferences(
      document,
      BPMN_MODEL_NAMESPACE,
      'participant',
      'processRef',
      targetNamespace,
      oldId,
      code
    )
    renameProcessReferences(
      document,
      BPMN_DI_NAMESPACE,
      'BPMNPlane',
      'bpmnElement',
      targetNamespace,
      oldId,
      code
    )
  }
  return new XMLSerializer().serializeToString(document)
}

function owningProcess(root: Element, type: ProcessModelType): Element {
  if (type === 'TBBPM' && root.localName === 'bpm' && root.namespaceURI === null) {
    return root
  }
  if (
    type === 'BPMN' &&
    root.localName === 'definitions' &&
    root.namespaceURI === BPMN_MODEL_NAMESPACE
  ) {
    const processes = Array.from(root.children).filter(
      (element) => element.localName === 'process' && element.namespaceURI === BPMN_MODEL_NAMESPACE
    )
    if (processes.length === 1) return processes[0]
  }
  throw new Error('Invalid process XML')
}

function renameProcessReferences(
  document: Document,
  namespace: string,
  elementName: string,
  attributeName: string,
  targetNamespace: string | null,
  oldId: string,
  newId: string
): void {
  for (const element of document.getElementsByTagNameNS(namespace, elementName)) {
    const reference = element.getAttribute(attributeName)
    if (reference === oldId) {
      element.setAttribute(attributeName, newId)
    } else if (reference && targetNamespace) {
      const colon = reference.indexOf(':')
      const prefix = reference.slice(0, colon)
      if (
        colon > 0 &&
        reference.slice(colon + 1) === oldId &&
        element.lookupNamespaceURI(prefix) === targetNamespace
      ) {
        element.setAttribute(attributeName, `${prefix}:${newId}`)
      }
    }
  }
}
