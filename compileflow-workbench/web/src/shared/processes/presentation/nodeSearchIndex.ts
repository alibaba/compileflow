import type { TFunction } from 'i18next'

import type { BaseNode } from '../types/flowDefinition'
import { nodeAncestors } from '../types/nodeHierarchy'

import { nodeDisplayLabel } from './useNodeDisplayLabel'

export interface NodeSearchEntry<T extends BaseNode> {
  node: T
  label: string
  kind: string
  scope: string
  depth: number
  terms: readonly string[]
}

export function normalizeNodeQuery(value: string): string {
  return value.normalize('NFKC').trim().toLowerCase()
}

/** A model projection only. Malformed parent references and cycles never hide nodes. */
export function buildNodeSearchIndex<T extends BaseNode>(
  nodes: readonly T[],
  t: TFunction
): NodeSearchEntry<T>[] {
  const byId = new Map(nodes.map((node) => [node.id, node]))
  const kinds = new Map<string, string>()
  const kindOf = (node: T) => {
    let kind = kinds.get(node.type)
    if (kind === undefined) {
      kind = nodeDisplayLabel(t, node.type)
      kinds.set(node.type, kind)
    }
    return kind
  }
  return nodes.map((node) => {
    const parents = [...nodeAncestors(node, byId)].reverse()
    const kind = kindOf(node)
    const label = node.name || kind
    const scope = parents.map((item) => item.name || kindOf(item)).join(' / ')
    const terms = [node.id, label, node.type, kind, scope, ...parents.map((item) => item.id)].map(
      normalizeNodeQuery
    )
    return { node, label, kind, scope, depth: parents.length, terms }
  })
}

export function matchNodeSearch<T extends BaseNode>(
  index: readonly NodeSearchEntry<T>[],
  query: string
): readonly NodeSearchEntry<T>[] {
  const term = normalizeNodeQuery(query)
  return term ? index.filter((entry) => entry.terms.some((value) => value.includes(term))) : index
}
