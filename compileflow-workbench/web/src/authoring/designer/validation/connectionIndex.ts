/** Buckets preserve the input order, including duplicates and dangling endpoints. */
export function indexConnections<T extends { sourceId: string; targetId: string }>(
  connections: readonly T[]
) {
  const incoming = new Map<string, T[]>()
  const outgoing = new Map<string, T[]>()
  for (const connection of connections) {
    const from = outgoing.get(connection.sourceId)
    if (from) from.push(connection)
    else outgoing.set(connection.sourceId, [connection])
    const to = incoming.get(connection.targetId)
    if (to) to.push(connection)
    else incoming.set(connection.targetId, [connection])
  }
  return { incoming, outgoing }
}

/** A terminal break/continue exits its enclosing scope through its structural end. */
export function isTerminalScopeExit(
  node: { type: string; parentId?: string },
  outgoingCount: number
): boolean {
  return (
    Boolean(node.parentId) &&
    (node.type === 'break' || node.type === 'continue') &&
    outgoingCount === 0
  )
}
