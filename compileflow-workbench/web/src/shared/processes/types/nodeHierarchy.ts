export interface HierarchicalNode {
  id: string
  parentId?: string
}

/** Nearest-first lexical ancestors. Broken links and cycles terminate the walk. */
export function* nodeAncestors<T extends HierarchicalNode>(
  node: T,
  nodesById: ReadonlyMap<string, T>
): Generator<T, void, unknown> {
  const visited = new Set([node.id])
  let parentId = node.parentId
  while (parentId && !visited.has(parentId)) {
    visited.add(parentId)
    const parent = nodesById.get(parentId)
    if (!parent) return
    yield parent
    parentId = parent.parentId
  }
}

/** A cycle also blocks reparenting, even when the candidate is not in that cycle. */
export function isNodeAncestor<T extends HierarchicalNode>(
  candidateId: string,
  node: T,
  nodesById: ReadonlyMap<string, T>
): boolean {
  const visited = new Set<string>()
  let parentId = node.parentId
  while (parentId) {
    if (parentId === candidateId) return true
    if (visited.has(parentId)) return true
    visited.add(parentId)
    parentId = nodesById.get(parentId)?.parentId
  }
  return false
}

/** Membership edits adopt siblings or retain direct children, never steal another scope's nodes. */
export function isContainerChildCandidate<T extends HierarchicalNode>(
  container: T,
  candidate: T,
  nodesById: ReadonlyMap<string, T>
): boolean {
  return (
    candidate.id !== container.id &&
    (candidate.parentId === container.parentId || candidate.parentId === container.id) &&
    !isNodeAncestor(candidate.id, container, nodesById)
  )
}
