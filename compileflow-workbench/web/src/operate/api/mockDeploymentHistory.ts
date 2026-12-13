import type {
  Deployment,
  DeploymentEvent,
  DeploymentEventListParams,
  DeploymentEventListResponse,
} from '@/shared/contracts'
import { decimalLongSchema } from '@/shared/contracts/decimalLong'

import { mockDeployments } from './mockDeploymentData'

const histories = new Map<string, DeploymentEvent[]>()
let nextEventId = 1n

export function appendMockDeploymentEvent(
  deployment: Deployment,
  type: DeploymentEvent['type'],
  fromPhase: DeploymentEvent['fromPhase'],
  reason: string | null = null,
  timestamp = new Date().toISOString()
) {
  const history = histories.get(deployment.id) ?? []
  const toPhase = deployment.status
  if (toPhase !== 'in_progress' && toPhase !== 'completed' && toPhase !== 'aborted') return
  const targetWeightBps =
    toPhase === 'in_progress'
      ? deployment.canaryWeightBps
      : toPhase === 'completed' && type !== 'RETIRED'
        ? 10_000
        : 0
  if (targetWeightBps == null) throw new Error('Active canary requires an explicit target weight')
  history.push({
    id: String(nextEventId++),
    sequence: String(history.length + 1),
    type,
    fromPhase,
    toPhase,
    targetWeightBps,
    actor: fromPhase === null ? deployment.createdBy : 'mock-user',
    reason,
    timestamp,
  })
  histories.set(deployment.id, history)
}

export function appendMockDeploymentCreation(
  deployment: Deployment,
  timestamp = new Date().toISOString()
) {
  const type =
    deployment.operation === 'retire'
      ? 'RETIRED'
      : deployment.status === 'in_progress'
        ? 'CANARY_STARTED'
        : deployment.status === 'aborted'
          ? 'ABORTED'
          : 'COMPLETED'
  appendMockDeploymentEvent(
    deployment,
    type,
    null,
    deployment.operation === 'retire' ? (deployment.notes ?? null) : null,
    timestamp
  )
}

// Seed only the fixture's known phase; do not invent its earlier transitions.
for (const deployment of mockDeployments) {
  appendMockDeploymentCreation(deployment, deployment.deployedAt ?? deployment.createdAt)
}

export function listMockDeploymentEvents(
  id: string,
  { afterSequence = '0', limit = 20 }: DeploymentEventListParams = {}
): DeploymentEventListResponse {
  decimalLongSchema(0n).parse(afterSequence)
  if (!Number.isInteger(limit) || limit < 1 || limit > 100)
    throw new Error('limit must be between 1 and 100')
  const after = BigInt(afterSequence)
  const candidates = (histories.get(id) ?? [])
    .filter((event) => BigInt(event.sequence) > after)
    .slice(0, limit + 1)
  const hasMore = candidates.length > limit
  const data = candidates.slice(0, limit).map((event) => ({ ...event }))
  return {
    data,
    hasMore,
    nextAfterSequence: hasMore ? data[data.length - 1].sequence : null,
  }
}
