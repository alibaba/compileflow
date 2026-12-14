import type { DurableWork } from '@/shared/api/durable'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

export interface ActiveOccurrence {
  key: string
  kind: DurableWork['kind']
  elementId: string
  frontierId: string
  sequence: string
  name: string
  scope: string | null
  detail?: string
  work: DurableWork
}

function requiredText(value: unknown): string | undefined {
  return typeof value === 'string' && value.trim() ? value : undefined
}

function occurrenceFrom(
  row: DurableWork,
  nodes: ReadonlyMap<string, UnifiedProcessDefinition['nodes'][number]>
): ActiveOccurrence | undefined {
  const item =
    row.kind === 'WAIT' ? row.waitOccurrence : row.kind === 'TIMER' ? row.timer : row.effect
  const elementId = requiredText(item.elementId)
  const frontierId = requiredText(item.frontierId)
  const sequence = requiredText(item.occurrenceSequence)
  const node = elementId ? nodes.get(elementId) : undefined
  if (!elementId || !frontierId || !sequence || !node) return undefined
  const detail =
    row.kind === 'WAIT'
      ? requiredText(row.waitOccurrence.event)
      : row.kind === 'TIMER'
        ? requiredText(row.timer.dueAt)
        : requiredText(row.effect.status)
  return {
    key: JSON.stringify([row.kind, frontierId, elementId, sequence]),
    kind: row.kind,
    elementId,
    frontierId,
    sequence,
    name: node.name || node.id,
    scope: node.parentId ?? null,
    detail,
    work: row,
  }
}

/** Current page only. Never derive completed/failed/history state from absence in Active Work. */
export function projectActiveOccurrences(
  definition: UnifiedProcessDefinition,
  work: readonly DurableWork[]
) {
  const nodes = new Map(definition.nodes.map((node) => [node.id, node]))
  const ambiguousDefinition = definition.nodes.some(
    (node) => node.type === 'bpmCall' || node.type === 'bpmn:CallActivity'
  )
  if (ambiguousDefinition || nodes.size !== definition.nodes.length) {
    return {
      occurrences: [] as ActiveOccurrence[],
      counts: new Map<string, number>(),
      unmapped: work.length,
      ambiguousDefinition,
    }
  }
  const occurrences: ActiveOccurrence[] = []
  const counts = new Map<string, number>()
  const seen = new Set<string>()
  let unmapped = 0
  for (const row of work) {
    const occurrence = occurrenceFrom(row, nodes)
    if (!occurrence) {
      unmapped++
      continue
    }
    if (seen.has(occurrence.key)) continue
    seen.add(occurrence.key)
    occurrences.push(occurrence)
    counts.set(occurrence.elementId, (counts.get(occurrence.elementId) ?? 0) + 1)
  }
  return { occurrences, counts, unmapped, ambiguousDefinition }
}
