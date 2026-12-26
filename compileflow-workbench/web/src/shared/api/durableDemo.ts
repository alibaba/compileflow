import { z } from 'zod'

import i18n from '@/shared/i18n'
import { createRandomUuid } from '@/shared/identifiers'

import type {
  DurableDefinition,
  DurableOutbox,
  DurableRun,
  DurableWork,
  listDurableRuns,
  resolveDurableEffect,
  resolveDurableOutbox,
  startDurablePreview,
  startDurableRun,
} from './durable'
import { executionJsonBody, requireObjectJson } from './executionJson'
import {
  getMockDeploymentRoute,
  getMockPublishedProcess,
  listMockDeploymentRoutes,
  listMockProcesses,
  listMockProcessVersions,
} from './mockProcessData'

// A page-local simulation. No engine, script, external action or network is invoked.
type Source = Omit<DurableDefinition, 'definitionDigest'>
type Entry = {
  run: DurableRun
  source: Source
  events: { sequence: string; code: string; recordedAt: string }[]
  deliveries: DurableOutbox[]
  work?: DurableWork
  input: string
  output?: string
  admission?: string
}

const runs = new Map<string, Entry>()
const iso = (ms = Date.now()) => new Date(ms).toISOString()
const hour = 3600000
const text = (zh: string, en: string) => (i18n.language?.startsWith('zh') ? zh : en)

function conflict(): never {
  throw new Error(
    text('记录已更新，请刷新后重试。', 'This record has changed. Refresh and try again.')
  )
}

function entry(id: string) {
  const value = runs.get(id)
  if (!value)
    throw new Error(
      text('本次演示中没有这条运行记录。', 'This run is not in the current demo session.')
    )
  return value
}

function record(item: Entry, code: string, at = iso(), delivery?: DurableOutbox['status']) {
  const { run, events, deliveries } = item
  events.push({ sequence: String(events.length + 1), code, recordedAt: at })
  run.updatedAt = at
  if (delivery)
    deliveries.push({
      runId: run.runId,
      processCode: run.processCode,
      eventId: createRandomUuid(),
      eventType: code,
      status: delivery,
      revision: '1',
      attemptCount: delivery === 'ABANDONED' ? 3 : 1,
      createdAt: at,
    })
}

function counts(work?: DurableWork) {
  return {
    waits: Number(work?.kind === 'WAIT'),
    timers: Number(work?.kind === 'TIMER'),
    effects: Number(work?.kind === 'EFFECT'),
    runningEffects: 0,
    unknownEffects: Number(work?.effect?.status === 'UNKNOWN'),
    reviewRequiredEffects: Number(!!work?.effect?.reviewRequiredAt),
  }
}

function create(source: Source, input: string, at = iso()): Entry {
  const { runId, namespace, processCode, version } = source
  const item: Entry = {
    source,
    input: requireObjectJson(input),
    events: [],
    deliveries: [],
    run: {
      runId: z.guid().parse(runId),
      namespace,
      processCode,
      version: version ?? undefined,
      createdAt: at,
      updatedAt: at,
      availableAt: at,
      status: 'RUNNABLE',
      control: { state: 'ACTIVE', revision: '0' },
      activeWork: counts(),
    },
  }
  record(item, 'RUN_CREATED', at)
  runs.set(runId, item)
  return item
}

function published(
  runId: string,
  processCode: string,
  version: string,
  aliasOrigin?: Source['aliasOrigin']
): Source {
  const { type, xml } = getMockPublishedProcess(processCode, version)
  return { runId, namespace: 'default', processCode, version, aliasOrigin, modelType: type, xml }
}

type Step = {
  kind: 'WAIT' | 'TIMER' | 'EFFECT'
  elementId: string
  event?: string
  durationMs?: number
}

function park(item: Entry, step: Step, ms = Date.now(), delivery = 'DELIVERED') {
  const at = iso(ms)
  const occurrence = {
    frontierId: createRandomUuid(),
    elementId: step.elementId,
    occurrenceSequence: '1',
  }
  if (step.kind === 'WAIT') {
    item.work = {
      kind: 'WAIT',
      waitOccurrence: { ...occurrence, createdAt: at, event: step.event },
    }
    record(item, 'WAIT_COMMITTED', at, delivery)
  } else if (step.kind === 'TIMER') {
    item.work = {
      kind: 'TIMER',
      timer: { ...occurrence, createdAt: at, dueAt: iso(ms + (step.durationMs ?? hour / 2)) },
    }
    record(item, 'TIMER_COMMITTED', at)
  } else {
    item.work = {
      kind: 'EFFECT',
      effect: {
        ...occurrence,
        effectId: createRandomUuid(),
        status: 'UNKNOWN',
        dispatchAttempts: 1,
        reconcileAttempts: 0,
        reviewRevision: '1',
        unknownSince: at,
        reviewRequiredAt: at,
        reviewReason: 'PAYMENT_RECEIPT_MISSING',
      },
    }
    record(item, 'EFFECT_COMMITTED', at)
    record(item, 'EFFECT_OUTCOME_UNKNOWN', at)
    record(item, 'EFFECT_REVIEW_REQUIRED', at, delivery)
  }
  item.run.activeWork = counts(item.work)
  item.run.status = 'WAITING'
}

function finish(
  item: Entry,
  status: 'SUCCEEDED' | 'FAILED' | 'CANCELLED',
  at = iso(),
  delivery = 'DELIVERED'
) {
  const { run } = item
  item.work = undefined
  run.status = status
  run.completedAt = at
  run.activeWork = counts()
  if (status === 'FAILED') {
    run.errorCode = 'PAYMENT_DECLINED'
    run.errorMessage = text(
      '未收到有效的扣款凭证，支付流程已结束。',
      'The payment ended without a valid charge receipt.'
    )
  }
  if (status !== 'SUCCEEDED' && !run.termination) {
    record(item, status === 'CANCELLED' ? 'RUN_CANCEL_REQUESTED' : 'RUN_FAILURE_REQUESTED', at)
    run.termination = {
      kind: status,
      requestedAt: at,
      failureCode: run.errorCode ?? null,
      failureMessage: run.errorMessage ?? null,
      intentId: createRandomUuid(),
      origin: 'OPERATOR',
      policy: { mode: 'WAIT_CONFIRMED', drainDuration: null, authorizationRef: 'demo' },
      drainDeadline: null,
      unresolvedAtSeal: [],
    }
  }
  record(item, `RUN_${status}`, at, delivery)
  return run
}

function complete(item: Entry, at = iso(), delivery = 'DELIVERED') {
  const step = item.work
  if (step?.kind === 'WAIT') record(item, 'WAIT_COMPLETED', at)
  if (step?.kind === 'TIMER') record(item, 'TIMER_FIRED', at)
  const output =
    item.run.processCode === 'agent-research-tbbpm'
      ? {
          brief: 'Competitive landscape',
          sourcesReviewed: 12,
          review: 'approved',
          reportId: 'BRIEF-' + item.run.runId.slice(-6),
        }
      : {
          event: step?.waitOccurrence?.event,
          elementId: step?.timer?.elementId ?? step?.waitOccurrence?.elementId,
        }
  item.output = executionJsonBody({ simulated: true, ...output }, 'params', item.input)
  return finish(item, 'SUCCEEDED', at, delivery)
}

function seed() {
  const now = Date.now()
  const sample = (
    index: number,
    code: string,
    version: string,
    age: number,
    input: Record<string, unknown>
  ) =>
    create(
      published('10000000-0000-4000-8000-' + String(index).padStart(12, '0'), code, version),
      JSON.stringify(input),
      iso(now - age * hour)
    )
  const review: Step = { kind: 'WAIT', elementId: 'reviewBrief', event: 'research.approved' }
  const charge: Step = { kind: 'EFFECT', elementId: 'charge' }
  const order: Step = { kind: 'WAIT', elementId: 'reviewOrder', event: 'order.approved' }
  const study = sample(1, 'agent-research-tbbpm', '1.0.0', 52, {
    topic: 'Warehouse robotics',
    markets: ['CN', 'EU'],
  })
  record(study, 'EFFECT_COMMITTED', iso(now - 51 * hour))
  record(study, 'EFFECT_RESULT_RECORDED', iso(now - 30 * hour))
  record(study, 'EFFECT_COMPLETED', iso(now - 27 * hour))
  park(study, review, now - hour / 12)
  park(
    sample(2, 'payment-process-tbbpm', '2.0.1', 3, { orderId: 'SO-2048', amount: 1260 }),
    charge,
    now - hour / 3
  )
  park(
    sample(3, 'order-approval-bpmn', '1.2.0', 8, { orderId: 'SO-2086', amount: 24800 }),
    order,
    now - hour,
    'PENDING'
  )
  park(
    sample(4, 'refund-workflow-tbbpm', '1.1.0', 12, { refundId: 'RF-1236', amount: 180 }),
    { kind: 'TIMER', elementId: 'refundDelay' },
    now - hour / 4
  )
  const done = sample(5, 'agent-research-tbbpm', '1.0.0', 92, { topic: 'Last-mile delivery' })
  park(done, review, now - 67 * hour)
  complete(done, iso(now - 36 * hour), 'ABANDONED')
  const failed = sample(6, 'payment-process-tbbpm', '2.0.1', 51, {
    orderId: 'SO-1988',
    amount: 420,
  })
  park(failed, charge, now - 50 * hour)
  record(failed, 'EFFECT_RESOLVED_FAIL_RUN', iso(now - 49 * hour))
  finish(failed, 'FAILED', iso(now - 49 * hour))
  const cancelled = sample(7, 'order-approval-bpmn', '1.2.0', 73, { orderId: 'SO-1892' })
  park(cancelled, order, now - 72 * hour)
  finish(cancelled, 'CANCELLED', iso(now - 64 * hour))
}
seed()

function page<T>(items: T[], cursor?: string, limit = 20) {
  const start = Number(cursor ?? 0)
  if (!Number.isSafeInteger(start) || start < 0 || !Number.isInteger(limit) || limit < 1) conflict()
  const end = start + limit
  return { items: items.slice(start, end), nextCursor: end < items.length ? String(end) : null }
}

export function list({ code, statuses, cursor, limit }: Parameters<typeof listDurableRuns>[0]) {
  return page(
    [...runs.values()]
      .map(({ run }) => run)
      .filter(
        (run) =>
          (!code || run.processCode === code) &&
          (!statuses || statuses.split(',').includes(run.status))
      )
      .sort((a, b) => b.updatedAt.localeCompare(a.updatedAt)),
    cursor,
    limit
  )
}

export const get = (id: string) => entry(id).run

export async function definition(id: string) {
  const { source } = entry(id)
  const bytes = new TextEncoder().encode(source.xml)
  const hash = await crypto.subtle.digest('SHA-256', bytes)
  const definitionDigest = Array.from(new Uint8Array(hash), (byte) =>
    byte.toString(16).padStart(2, '0')
  ).join('')
  return { ...source, definitionDigest }
}

export function result(id: string) {
  const { run, output } = entry(id)
  if (output && run.status === 'SUCCEEDED')
    return `{"runId":"${id}","outcome":"SUCCEEDED","output":${output}}`
  return JSON.stringify({
    runId: id,
    outcome: run.completedAt ? run.status : 'NOT_COMPLETED',
    errorCode: run.errorCode,
    errorMessage: run.errorMessage,
  })
}

export function timeline(id: string, cursor?: string) {
  const { events } = entry(id)
  return { runId: id, snapshotSequence: String(events.length), ...page(events, cursor) }
}

export function activeWork(id: string, cursor?: string) {
  const { work } = entry(id)
  return page(work ? [work] : [], cursor)
}

export function outbox(code?: string, cursor?: string) {
  return page(
    [...runs.values()]
      .flatMap((item) => item.deliveries)
      .filter((event) => !code || event.processCode === code)
      .sort((a, b) => b.createdAt.localeCompare(a.createdAt)),
    cursor
  )
}

type Start = Parameters<typeof startDurableRun>[0]
type Preview = Parameters<typeof startDurablePreview>[0]

function resolveSource({ runId, processCode, routing }: Start) {
  if (routing.version && !routing.alias) return published(runId, processCode, routing.version)
  const alias = routing.alias
  if (!alias || routing.version) conflict()
  const route = getMockDeploymentRoute(processCode, alias)
  if (!route?.stableVersion)
    throw new Error(text('该别名没有生效版本。', 'The alias has no active version.'))
  const bucket = parseInt(runId.slice(0, 8), 16) % 10000
  const candidate = route.candidateVersion && bucket < (route.candidateWeightBps ?? 0)
  const version = candidate ? route.candidateVersion! : route.stableVersion
  return published(runId, processCode, version, {
    alias,
    revision: route.revision,
    target: candidate ? 'CANDIDATE' : 'STABLE',
    selectionReason: candidate ? 'CANARY' : 'STABLE',
    targetingPolicy: route.targetingPolicy ?? null,
  })
}

export function catalog() {
  const routes = listMockDeploymentRoutes()
  return listMockProcesses({ pageSize: 100 })
    .data.map(({ code, name }) => ({
      code,
      name,
      versions: listMockProcessVersions(code).data.map((item) => item.version),
      aliases: routes
        .filter((route) => route.processCode === code && route.stableVersion)
        .map((route) => route.alias),
    }))
    .filter((item) => item.versions.length)
}

function timerStep(element: Element, elementId: string): Step {
  const duration = element
    .getAttribute('duration')
    ?.match(/^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$/)
  const durationMs = duration
    ? (Number(duration[1] ?? 0) * 24 + Number(duration[2] ?? 0)) * hour +
      Number(duration[3] ?? 0) * 60000 +
      Number(duration[4] ?? 0) * 1000
    : undefined
  return { kind: 'TIMER', elementId, durationMs }
}

// Project one intervention from the frozen source. The demo never evaluates the XML.
function firstStep(source: Source): Step | undefined {
  const doc = new DOMParser().parseFromString(source.xml, 'application/xml')
  if (doc.querySelector('parsererror'))
    throw new Error(text('流程 XML 无效。', 'Invalid workflow XML.'))
  for (const element of doc.getElementsByTagName('*')) {
    const elementId = element.getAttribute('id')
    if (!elementId) continue
    if (element.localName === 'timerTask') return timerStep(element, elementId)
    if (element.localName === 'waitTask' || element.localName === 'receiveTask') {
      const ref = element.getAttribute('messageRef')
      const message = ref
        ? Array.from(doc.getElementsByTagNameNS('*', 'message')).find(
            (node) => node.getAttribute('id') === ref
          )
        : undefined
      return {
        kind: 'WAIT',
        elementId,
        event: element.getAttribute('event') ?? message?.getAttribute('name') ?? ref ?? undefined,
      }
    }
    if (elementId === 'charge' && source.processCode === 'payment-process-tbbpm')
      return { kind: 'EFFECT', elementId }
  }
}

function admit(request: Start | Preview, resolve: () => Source) {
  const admission = JSON.stringify(request)
  const existing = runs.get(request.runId)
  if (existing) {
    if (existing.admission !== admission) conflict()
    return existing.run
  }
  const source = resolve()
  const step = firstStep(source)
  const item = create(source, request.paramsJson)
  item.admission = admission
  if (step) park(item, step)
  else complete(item)
  return item.run
}

export const start = (request: Start) => admit(request, () => resolveSource(request))
export const preview = (request: Preview) =>
  admit(request, () => ({
    runId: request.runId,
    namespace: 'default',
    processCode: request.code,
    version: null,
    modelType: request.modelType,
    xml: request.xml,
  }))

// Simulate a callback or time passing only in this local data source.
// Real wait credentials stay outside the browser.
export function advance(id: string, frontierId: string, revision: string) {
  const item = entry(id)
  const { work, run } = item
  const pending = work?.waitOccurrence ?? work?.timer
  if (
    !pending ||
    pending.frontierId !== frontierId ||
    run.control.state !== 'ACTIVE' ||
    run.control.revision !== revision ||
    run.completedAt
  )
    conflict()
  return complete(item)
}

export function control(
  id: string,
  operation: 'cancel' | 'pause' | 'resume',
  revision: string,
  reason?: string
) {
  const item = entry(id)
  const { run } = item
  if (run.completedAt || run.termination) conflict()
  if (operation === 'cancel') {
    if (item.work?.kind === 'EFFECT') {
      const requestedAt = iso()
      run.termination = {
        kind: 'CANCELLED',
        requestedAt,
        failureCode: null,
        failureMessage: null,
        intentId: createRandomUuid(),
        origin: 'OPERATOR',
        policy: { mode: 'WAIT_CONFIRMED', drainDuration: null, authorizationRef: 'demo' },
        drainDeadline: null,
        unresolvedAtSeal: [],
      }
      record(item, 'RUN_CANCEL_REQUESTED', requestedAt)
      return run
    }
    return finish(item, 'CANCELLED')
  }
  if (
    !reason?.trim() ||
    revision !== run.control.revision ||
    (operation === 'pause') !== (run.control.state === 'ACTIVE')
  )
    conflict()
  run.control = {
    state: operation === 'pause' ? 'PAUSED' : 'ACTIVE',
    revision: String(BigInt(revision) + 1n),
  }
  if (operation === 'pause') record(item, 'RUN_PAUSE_REQUESTED')
  record(item, operation === 'pause' ? 'RUN_PAUSED' : 'RUN_RESUMED')
  return run
}

export function resolveEffect(
  id: string,
  effectId: string,
  request: Parameters<typeof resolveDurableEffect>[2]
) {
  const item = entry(id)
  const effect = item.work?.effect
  const { decision, reason, expectedReviewRevision, resultJson } = request
  if (
    !effect ||
    effect.effectId !== effectId ||
    expectedReviewRevision !== effect.reviewRevision ||
    !reason.trim()
  )
    conflict()
  if (!['CONFIRM_SUCCEEDED', 'CONFIRM_NOT_EXECUTED_RETRY', 'FAIL_RUN'].includes(decision))
    conflict()
  const receipt = decision === 'CONFIRM_SUCCEEDED' ? requireObjectJson(resultJson ?? '{}') : '{}'
  record(item, `EFFECT_RESOLVED_${decision}`)
  if (item.run.termination) return finish(item, 'CANCELLED')
  if (decision === 'FAIL_RUN') return finish(item, 'FAILED')
  if (decision === 'CONFIRM_NOT_EXECUTED_RETRY') record(item, 'EFFECT_REDISPATCH_SCHEDULED')
  record(item, 'EFFECT_RESULT_RECORDED')
  record(item, 'EFFECT_COMPLETED')
  item.output = executionJsonBody({ simulated: true, decision }, 'result', receipt)
  return finish(item, 'SUCCEEDED')
}

export function resolveOutbox(
  id: string,
  eventId: string,
  request: Parameters<typeof resolveDurableOutbox>[2]
) {
  const item = entry(id)
  const event = item.deliveries.find((candidate) => candidate.eventId === eventId)
  const { expectedRevision, reason, decision } = request
  if (
    !event ||
    !reason.trim() ||
    event.revision !== expectedRevision ||
    !['ABANDONED', 'PENDING'].includes(event.status) ||
    !['ABANDON', 'RETRY'].includes(decision)
  )
    conflict()
  event.status = decision === 'RETRY' ? 'PENDING' : 'ABANDONED'
  event.revision = String(BigInt(event.revision) + 1n)
  record(item, `OUTBOX_RESOLVED_${event.status}`)
  const receipt = { ...event }
  if (decision === 'RETRY') {
    // Model successful dispatch after the resolution receipt, without a background timer.
    event.status = 'DELIVERED'
    event.attemptCount++
    event.revision = String(BigInt(event.revision) + 1n)
  }
  return receipt
}
