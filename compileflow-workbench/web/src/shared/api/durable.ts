import { z } from 'zod'

import apiClient from '@/shared/api/client'
import { handleApiError } from '@/shared/api/errorHandler'
import { executionJsonBody, executionJsonResponse } from '@/shared/api/executionJson'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import type { ProcessModelType } from '@/shared/contracts'
import { decimalLongSchema } from '@/shared/contracts/decimalLong'

export const durableRunSchema = z.object({
  runId: z.guid(),
  namespace: z.string(),
  processCode: z.string(),
  version: z.string().optional(),
  status: z.enum(['RUNNABLE', 'RUNNING', 'WAITING', 'SUCCEEDED', 'FAILED', 'CANCELLED']),
  control: z.object({
    state: z.enum(['ACTIVE', 'PAUSE_REQUESTED', 'PAUSED']),
    revision: decimalLongSchema(0n),
  }),
  activeWork: z.object({
    waits: z.number().int().nonnegative(),
    timers: z.number().int().nonnegative(),
    effects: z.number().int().nonnegative(),
    runningEffects: z.number().int().nonnegative(),
    unknownEffects: z.number().int().nonnegative(),
    reviewRequiredEffects: z.number().int().nonnegative(),
  }),
  availableAt: z.string(),
  createdAt: z.string(),
  updatedAt: z.string(),
  completedAt: z.string().optional(),
  errorCode: z.string().optional(),
  errorMessage: z.string().optional(),
  termination: z
    .object({
      kind: z.enum(['FAILED', 'CANCELLED']),
      requestedAt: z.string(),
      failureCode: z.string().nullable(),
      failureMessage: z.string().nullable(),
      intentId: z.guid(),
      origin: z.string(),
      policy: z
        .object({
          mode: z.enum(['WAIT_CONFIRMED', 'BOUNDED_DRAIN']),
          drainDuration: z.string().nullable(),
          authorizationRef: z.string(),
        })
        .passthrough(),
      drainDeadline: z.string().nullable(),
      unresolvedAtSeal: z.array(z.guid()).max(4096),
    })
    .passthrough()
    .optional(),
  retry: z.record(z.string(), z.unknown()).optional(),
})
export type DurableRun = z.infer<typeof durableRunSchema>
const page = <T extends z.ZodType>(item: T) =>
  z.object({ items: z.array(item), nextCursor: z.string().nullable() })
const occurrenceIdentity = {
  frontierId: z.string().min(1),
  elementId: z.string().min(1),
  occurrenceSequence: decimalLongSchema(1n),
}
const workSchema = z.discriminatedUnion('kind', [
  z.object({
    kind: z.literal('WAIT'),
    waitOccurrence: z.object({
      ...occurrenceIdentity,
      event: z.string().optional(),
      createdAt: z.string(),
      dueAt: z.string().optional(),
    }),
    timer: z.never().optional(),
    effect: z.never().optional(),
  }),
  z.object({
    kind: z.literal('TIMER'),
    waitOccurrence: z.never().optional(),
    timer: z.object({
      ...occurrenceIdentity,
      createdAt: z.string(),
      dueAt: z.string(),
    }),
    effect: z.never().optional(),
  }),
  z.object({
    kind: z.literal('EFFECT'),
    waitOccurrence: z.never().optional(),
    timer: z.never().optional(),
    effect: z.object({
      ...occurrenceIdentity,
      effectId: z.string().min(1),
      status: z.enum(['PENDING', 'RUNNING', 'UNKNOWN', 'COMPLETED', 'CANCELLED']),
      dispatchAttempts: z.number().int().nonnegative(),
      reconcileAttempts: z.number().int().nonnegative(),
      readinessCode: z
        .enum(['PROCESS_RUNTIME_NOT_READY', 'ACTION_NOT_READY', 'RECONCILE_ACTION_NOT_READY'])
        .optional(),
      nextAttemptAt: z.string().optional(),
      unknownSince: z.string().optional(),
      reviewRevision: decimalLongSchema(0n),
      reviewRequiredAt: z.string().optional(),
      reviewReason: z.string().optional(),
    }),
  }),
])
const outboxSchema = z
  .object({
    runId: z.guid(),
    processCode: z.string(),
    eventId: z.string(),
    eventType: z.string(),
    status: z.string(),
    revision: decimalLongSchema(0n),
    attemptCount: z.number().int(),
    createdAt: z.string(),
  })
  .passthrough()
export type DurableWork = z.infer<typeof workSchema>
export type DurableOutbox = z.infer<typeof outboxSchema>
const definitionSchema = z.object({
  runId: z.guid(),
  namespace: z.string(),
  processCode: z.string(),
  version: z.string().nullable(),
  modelType: z.enum(['BPMN', 'TBBPM']),
  definitionDigest: z.string(),
  xml: z.string(),
  aliasOrigin: z
    .object({
      alias: z.string(),
      revision: decimalLongSchema(1n),
      target: z.string(),
      selectionReason: z.string(),
      targetingPolicy: z.string().nullable(),
    })
    .optional(),
})
export type DurableDefinition = z.infer<typeof definitionSchema>
const timelineSchema = z.object({
  runId: z.guid(),
  snapshotSequence: decimalLongSchema(1n),
  items: z.array(
    z
      .object({
        sequence: decimalLongSchema(1n),
        code: z.string(),
        recordedAt: z.string(),
      })
      .transform(({ code, ...event }) => ({ ...event, eventCode: code }))
  ),
  nextCursor: z.string().nullable(),
})
export type DurableTimeline = z.infer<typeof timelineSchema>
const resultSchema = z.object({
  runId: z.guid(),
  outcome: z.enum(['NOT_COMPLETED', 'SUCCEEDED', 'FAILED', 'CANCELLED']),
  output: z.record(z.string(), z.unknown()).optional(),
  errorCode: z.string().optional(),
  errorMessage: z.string().optional(),
})
export type DurableResult = z.infer<typeof resultSchema>
/** Validated status and the original JSON, including exact numeric values, for display. */
export interface DurableResultDocument {
  outcome: DurableResult['outcome']
  json: string
}

async function read<T extends z.ZodType>(
  schema: T,
  request: Promise<unknown>
): Promise<z.infer<T>> {
  return schema.parse(
    await request.catch((error: unknown) => {
      throw handleApiError(error)
    })
  )
}
function requireRunIdentity<T extends { runId: string }>(response: T, id: string): T {
  if (response.runId !== id) throw new Error('Run response identity did not match the request')
  return response
}

async function readForRun<T extends z.ZodType<{ runId: string }>>(
  schema: T,
  id: string,
  request: Promise<unknown>
): Promise<z.infer<T>> {
  return requireRunIdentity(await read(schema, request), id)
}

// Choose the transport before constructing a request. Both destinations pass
// through the same response schemas and identity checks.
function requestDurable(
  local: (demo: typeof import('./durableDemo')) => unknown,
  connected: () => Promise<unknown>
): Promise<unknown> {
  return isStandaloneMode() ? import('./durableDemo').then(local) : connected()
}

const runPath = (id: string) => `/api/durable/runs/${encodeURIComponent(id)}`
export const listDurableRuns = (params: {
  code?: string
  statuses?: string
  cursor?: string
  limit?: number
}) =>
  read(
    page(durableRunSchema),
    requestDurable(
      (demo) => demo.list(params),
      () => apiClient.get('/api/durable/runs', { params })
    )
  )
export const getDurableRun = (id: string) =>
  readForRun(
    durableRunSchema,
    id,
    requestDurable(
      (demo) => demo.get(id),
      () => apiClient.get(runPath(id))
    )
  )
export const getDurableDefinition = (id: string) =>
  readForRun(
    definitionSchema,
    id,
    requestDurable(
      (demo) => demo.definition(id),
      () => apiClient.get(`${runPath(id)}/definition`)
    )
  )
export async function getDurableResult(id: string): Promise<DurableResultDocument> {
  const json = await read(
    z.string(),
    requestDurable(
      (demo) => demo.result(id),
      () => apiClient.get(`${runPath(id)}/result`, executionJsonResponse)
    )
  )
  const result = requireRunIdentity(resultSchema.parse(JSON.parse(json)), id)
  return { outcome: result.outcome, json }
}
export const listDurableTimelineEvents = (id: string, cursor?: string) =>
  readForRun(
    timelineSchema,
    id,
    requestDurable(
      (demo) => demo.timeline(id, cursor),
      () => apiClient.get(`${runPath(id)}/timeline`, { params: { cursor } })
    )
  )
export const listDurableActiveWork = (id: string, cursor?: string) =>
  read(
    page(workSchema),
    requestDurable(
      (demo) => demo.activeWork(id, cursor),
      () => apiClient.get(`${runPath(id)}/active-work`, { params: { cursor } })
    )
  )
export const listDurableOutboxEvents = (code?: string, cursor?: string) =>
  read(
    page(outboxSchema),
    requestDurable(
      (demo) => demo.outbox(code, cursor),
      () => apiClient.get('/api/durable/outbox', { params: { code, cursor } })
    )
  )
// Mutations are never automatically retried. The caller allocates and retains the Run ID before submission.
export const startDurableRun = (request: {
  runId: string
  processCode: string
  routing: { version?: string; alias?: string }
  paramsJson: string
}) => {
  const { runId, processCode, routing, paramsJson } = request
  return readForRun(
    durableRunSchema,
    runId,
    requestDurable(
      (demo) => demo.start(request),
      () =>
        apiClient.post(
          '/api/durable/runs',
          executionJsonBody({ runId, processCode, routing }, 'params', paramsJson),
          { headers: { 'Content-Type': 'application/json' } }
        )
    )
  )
}
export const startDurablePreview = (request: {
  runId: string
  code: string
  modelType: ProcessModelType
  xml: string
  paramsJson: string
}) => {
  const { runId, code, modelType, xml, paramsJson } = request
  return readForRun(
    durableRunSchema,
    runId,
    requestDurable(
      (demo) => demo.preview(request),
      () =>
        apiClient.post(
          '/api/durable/preview-runs',
          executionJsonBody({ runId, code, modelType, xml }, 'params', paramsJson),
          { headers: { 'Content-Type': 'application/json' } }
        )
    )
  )
}
export const controlDurableRun = (
  id: string,
  operation: 'cancel' | 'pause' | 'resume',
  revision: string,
  reason: string
) =>
  readForRun(
    durableRunSchema,
    id,
    requestDurable(
      (demo) => demo.control(id, operation, revision, reason),
      () =>
        apiClient.post(
          `${runPath(id)}/${operation}`,
          operation === 'cancel' ? undefined : { expectedControlRevision: revision, reason }
        )
    )
  )
export const resolveDurableEffect = (
  id: string,
  effectId: string,
  request: {
    expectedReviewRevision: string
    decision: string
    reason: string
    resultJson?: string
  }
) => {
  const { expectedReviewRevision, decision, reason, resultJson } = request
  return readForRun(
    durableRunSchema,
    id,
    requestDurable(
      (demo) => demo.resolveEffect(id, effectId, request),
      () =>
        apiClient.post(
          `${runPath(id)}/effects/${encodeURIComponent(effectId)}/resolve`,
          executionJsonBody({ expectedReviewRevision, decision, reason }, 'result', resultJson),
          { headers: { 'Content-Type': 'application/json' } }
        )
    )
  )
}
export const resolveDurableOutbox = async (
  id: string,
  eventId: string,
  request: { expectedRevision: string; decision: string; reason: string }
) => {
  const response = await readForRun(
    outboxSchema,
    id,
    requestDurable(
      (demo) => demo.resolveOutbox(id, eventId, request),
      () => apiClient.post(`${runPath(id)}/outbox/${encodeURIComponent(eventId)}/resolve`, request)
    )
  )
  if (response.eventId !== eventId)
    throw new Error('Outbox response identity did not match the request')
  return response
}
