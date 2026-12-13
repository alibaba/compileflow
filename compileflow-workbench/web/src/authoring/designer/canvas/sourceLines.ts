import { escapeXml } from '@/shared/processes/serialization/xmlEscaping'
import type { ProcessNode } from '@/shared/processes/types/flowDefinition'

/**
 * Index only the two serializers' canonical opening lines. An editable draft is
 * never eligible. Both codecs put the escaped id first, including in subflows.
 */
export function sourceLines(xml: string, nodes: readonly ProcessNode[]) {
  const declarations = new Map<string, ProcessNode>()
  for (const node of nodes) {
    const tag = node.type.replace(/^bpmn:([A-Z])/, (prefix) => prefix.toLowerCase())
    declarations.set('<' + tag + ' id="' + escapeXml(node.id) + '"', node)
  }
  const byLine = new Map<number, ProcessNode>()
  const byId = new Map<string, number>()
  let line = 0
  for (const text of xml.split('\n')) {
    line++
    const key = text.match(/^\s*(<[\w:]+ id="[^"]*")/)?.[1]
    const node = key && declarations.get(key)
    if (!node) continue
    byLine.set(line, node)
    byId.set(node.id, line)
  }
  return { byLine, byId }
}
