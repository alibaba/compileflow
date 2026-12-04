import { AxiosError, type AxiosRequestConfig, type InternalAxiosRequestConfig } from 'axios'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import {
  controlDurableRun,
  getDurableDefinition,
  getDurableResult,
  getDurableRun,
  listDurableTimelineEvents,
  resolveDurableEffect,
  resolveDurableOutbox,
  startDurablePreview,
  startDurableRun,
  type DurableRun,
} from '@/shared/api/durable'

const { adapter } = vi.hoisted(() => ({ adapter: vi.fn() }))

vi.mock('axios', async (importOriginal) => {
  const original = await importOriginal<typeof import('axios')>()
  return {
    ...original,
    default: {
      ...original.default,
      // Replace only network I/O: ApiClient, Axios transforms and response validation stay real.
      create: (config: AxiosRequestConfig) => original.default.create({ ...config, adapter }),
    },
  }
})

const run: DurableRun = {
  runId: 'd2b6d81c-d1ea-4c5d-a261-ef92937ec995',
  namespace: 'default',
  processCode: 'order',
  status: 'RUNNABLE',
  control: { state: 'ACTIVE', revision: '0' },
  activeWork: {
    waits: 0,
    timers: 0,
    effects: 0,
    runningEffects: 0,
    unknownEffects: 0,
    reviewRequiredEffects: 0,
  },
  availableAt: '2026-10-15T00:00:00Z',
  createdAt: '2026-10-15T00:00:00Z',
  updatedAt: '2026-10-15T00:00:00Z',
}
const startMetadata = {
  runId: run.runId,
  processCode: 'order"quoted\\code',
  routing: { alias: 'live"alias' },
}
const previewMetadata = {
  runId: run.runId,
  code: 'preview',
  modelType: 'TBBPM' as const,
  xml: '<bpm code="preview">\n</bpm>',
}
const effectMetadata = {
  expectedReviewRevision: '7',
  decision: 'CONFIRM_SUCCEEDED',
  reason: 'Checked "external" ledger\nwith operator',
}
const endpoints = [
  {
    name: 'start',
    field: 'params',
    path: '/api/durable/runs',
    metadata: startMetadata,
    submit: (paramsJson: string) => startDurableRun({ ...startMetadata, paramsJson }),
  },
  {
    name: 'preview',
    field: 'params',
    path: '/api/durable/preview-runs',
    metadata: previewMetadata,
    submit: (paramsJson: string) => startDurablePreview({ ...previewMetadata, paramsJson }),
  },
  {
    name: 'effect result',
    field: 'result',
    path: `/api/durable/runs/${run.runId}/effects/effect%2F1/resolve`,
    metadata: effectMetadata,
    submit: (resultJson: string) =>
      resolveDurableEffect(run.runId, 'effect/1', { ...effectMetadata, resultJson }),
  },
]

beforeEach(() => {
  adapter.mockReset().mockImplementation(async (config: InternalAxiosRequestConfig) => ({
    data: run,
    status: 200,
    statusText: 'OK',
    headers: {},
    config,
  }))
})

describe.each(endpoints)('Durable $name Axios request', ({ submit, field, path, metadata }) => {
  it.each([
    '-0.0',
    '1.00',
    '9007199254740993',
    '0.12345678901234567890123456789',
    '1e0',
    '-1E-400',
    '1E400',
  ])('preserves the original %s token through the actual request transform', async (number) => {
    const source = ` {"value":${number},"nested":[${number}]} `

    await expect(submit(source)).resolves.toEqual(run)

    expect(adapter).toHaveBeenCalledOnce()
    const request = adapter.mock.calls[0]![0] as InternalAxiosRequestConfig
    expect(request.url).toBe(path)
    expect(request.headers.getContentType()).toBe('application/json')
    expect(request.timeout).toBe(30_000)
    expect(request.data).toContain(`"${field}":${source}`)
    expect(JSON.parse(request.data as string)).toMatchObject(metadata)
  })

  it.each(['null', '[]', '1', '"text"', '{"incomplete":', '{} , "params":{}'])(
    'rejects invalid object JSON %s before transport',
    (source) => {
      expect(() => submit(source)).toThrow()
      expect(adapter).not.toHaveBeenCalled()
    }
  )
})

it('preserves duplicate properties for server validation rather than silently choosing the last', async () => {
  const source = '{"value":-0.0,"value":1.00}'
  await startDurableRun({ ...startMetadata, paramsJson: source })
  expect(adapter.mock.calls[0]![0].data).toContain(`"params":${source}`)
})

it('keeps an omitted Effect result omitted', async () => {
  await resolveDurableEffect(run.runId, 'effect/1', effectMetadata)
  expect(adapter.mock.calls[0]![0].data).toBe(JSON.stringify(effectMetadata))
})

it('still rejects an invalid server response after a raw JSON submission', async () => {
  adapter.mockImplementation(async (config: InternalAxiosRequestConfig) => ({
    data: { ...run, status: 'UNKNOWN_RUNTIME_STATUS' },
    status: 200,
    statusText: 'OK',
    headers: {},
    config,
  }))
  await expect(startDurableRun({ ...startMetadata, paramsJson: '{}' })).rejects.toThrow()
  expect(adapter).toHaveBeenCalledOnce()
})

it.each(['9007199254740993', '0.12345678901234567890123456789', '1.00', '-0.0', '1E400'])(
  'preserves the original %s result token through the actual response transform',
  async (number) => {
    const source = `{"runId":"${run.runId}","outcome":"SUCCEEDED","output":{"value":${number}}}`
    adapter.mockImplementation(async (config: InternalAxiosRequestConfig) => ({
      data: source,
      status: 200,
      statusText: 'OK',
      headers: { 'content-type': 'application/json' },
      config,
    }))

    const document = await getDurableResult(run.runId)

    expect(document).toEqual({ outcome: 'SUCCEEDED', json: source })
  }
)

const otherRunId = 'f47ac10b-58cc-4372-a567-0e02b2c3d479'

function respondWith(body: unknown) {
  adapter.mockImplementation(async (config: InternalAxiosRequestConfig) => ({
    data: JSON.stringify(body),
    status: 200,
    statusText: 'OK',
    headers: { 'content-type': 'application/json' },
    config,
  }))
}

it.each([
  ['get Run', () => getDurableRun(run.runId)],
  ['start Run', () => startDurableRun({ ...startMetadata, paramsJson: '{}' })],
  ['start preview', () => startDurablePreview({ ...previewMetadata, paramsJson: '{}' })],
  ['control Run', () => controlDurableRun(run.runId, 'pause', '0', 'review')],
  ['resolve Effect', () => resolveDurableEffect(run.runId, 'effect/1', effectMetadata)],
] as const)('rejects a mismatched Run identity from %s', async (_, request) => {
  respondWith({ ...run, runId: otherRunId })
  await expect(request()).rejects.toThrow('Run response identity did not match the request')
  expect(adapter).toHaveBeenCalledOnce()
})

it('rejects a mismatched definition, timeline, or raw result even if all fields are valid', async () => {
  respondWith({
    runId: otherRunId,
    namespace: 'default',
    processCode: 'order',
    version: 'v1',
    modelType: 'TBBPM',
    definitionDigest: 'digest',
    xml: '<bpm/>',
  })
  await expect(getDurableDefinition(run.runId)).rejects.toThrow('Run response identity')
  respondWith({ runId: otherRunId, snapshotSequence: '1', items: [], nextCursor: null })
  await expect(listDurableTimelineEvents(run.runId)).rejects.toThrow('Run response identity')
  respondWith({ runId: otherRunId, outcome: 'SUCCEEDED', output: { value: 1 } })
  await expect(getDurableResult(run.runId)).rejects.toThrow('Run response identity')
})

it('rejects a mismatched Outbox event or owning Run', async () => {
  const event = {
    runId: run.runId,
    processCode: 'order',
    eventId: '00000000-0000-4000-8000-000000000101',
    eventType: 'RUN_COMPLETED',
    status: 'ABANDONED',
    revision: '1',
    attemptCount: 1,
    createdAt: run.createdAt,
  }
  const resolve = () =>
    resolveDurableOutbox(run.runId, event.eventId, {
      expectedRevision: '0',
      decision: 'ABANDON',
      reason: 'verified',
    })
  respondWith({ ...event, runId: otherRunId })
  await expect(resolve()).rejects.toThrow('Run response identity')
  respondWith({ ...event, eventId: '00000000-0000-4000-8000-000000000102' })
  await expect(resolve()).rejects.toThrow('Outbox response identity')
  respondWith(event)
  await expect(resolve()).resolves.toEqual(event)
})

it('preserves ProblemDetail errors when reading a result as raw JSON', async () => {
  adapter.mockImplementation(async (config: InternalAxiosRequestConfig) => {
    throw new AxiosError('Too Many Requests', AxiosError.ERR_BAD_REQUEST, config, undefined, {
      data: JSON.stringify({ title: 'Busy', detail: 'Query limit reached', code: 'DURABLE_BUSY' }),
      status: 429,
      statusText: 'Too Many Requests',
      headers: { 'content-type': 'application/problem+json' },
      config,
    })
  })

  await expect(getDurableResult(run.runId)).rejects.toMatchObject({
    code: 'DURABLE_BUSY',
    message: 'Query limit reached',
    context: { statusCode: 429 },
  })
})

it.each(['not JSON', '{"outcome":"UNSUPPORTED"}'])(
  'rejects an invalid raw result response: %s',
  async (source) => {
    adapter.mockImplementation(async (config: InternalAxiosRequestConfig) => ({
      data: source,
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
    }))
    await expect(getDurableResult(run.runId)).rejects.toThrow()
  }
)

it.each([
  { drainDuration: 'PT0.001S', drainDeadline: '2026-10-15T00:00:01.001Z' },
  { drainDuration: 'PT30S', drainDeadline: '2026-10-15T00:00:31Z' },
  { drainDuration: 'PT24H', drainDeadline: '2026-10-16T00:00:01Z' },
])(
  'retains bounded termination with duration $drainDuration',
  async ({ drainDuration, drainDeadline }) => {
    const termination = {
      kind: 'CANCELLED',
      requestedAt: '2026-10-15T00:00:01Z',
      failureCode: null,
      failureMessage: null,
      intentId: '9c5e0324-e6d5-4e93-b7d4-bf3dc3122d3e',
      origin: 'APPLICATION_CANCEL',
      policy: { mode: 'BOUNDED_DRAIN', drainDuration, authorizationRef: 'trusted-policy-v1' },
      drainDeadline,
      unresolvedAtSeal: ['7ef90ade-eaae-49ea-a8f7-4326f9cb47f1'],
    }
    adapter.mockImplementation(async (config: InternalAxiosRequestConfig) => ({
      data: {
        ...run,
        status: 'CANCELLED',
        updatedAt: drainDeadline,
        completedAt: drainDeadline,
        termination,
      },
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
    }))
    expect((await getDurableRun(run.runId)).termination).toEqual(termination)
  }
)

const failedTermination = {
  kind: 'FAILED',
  requestedAt: '2026-10-15T00:00:01Z',
  failureCode: 'PROCESS_FAILED',
  failureMessage: 'Process execution failed',
  intentId: '9c5e0324-e6d5-4e93-b7d4-bf3dc3122d3e',
  origin: 'PROCESS_FAILURE',
  policy: { mode: 'WAIT_CONFIRMED', drainDuration: null, authorizationRef: 'kernel-default' },
  drainDeadline: null,
  unresolvedAtSeal: [],
}
const terminationResponse =
  (termination: object) => async (config: InternalAxiosRequestConfig) => ({
    data: { ...run, termination },
    status: 200,
    statusText: 'OK',
    headers: {},
    config,
  })

it('retains the committed termination identity and settlement policy', async () => {
  adapter.mockImplementation(terminationResponse(failedTermination))
  expect((await getDurableRun(run.runId)).termination).toEqual(failedTermination)
})

it.each([
  'intentId',
  'origin',
  'policy',
  'unresolvedAtSeal',
  'failureCode',
  'failureMessage',
  'drainDeadline',
])('rejects termination missing %s', async (field) => {
  const incomplete = Object.fromEntries(
    Object.entries(failedTermination).filter(([name]) => name !== field)
  )
  adapter.mockImplementation(terminationResponse(incomplete))
  await expect(getDurableRun(run.runId)).rejects.toThrow()
})

it.each([
  ['null intent identity', { ...failedTermination, intentId: null }],
  [
    'missing authorization reference',
    { ...failedTermination, policy: { mode: 'WAIT_CONFIRMED', drainDuration: null } },
  ],
  [
    'unknown stop policy',
    {
      ...failedTermination,
      policy: { mode: 'ABANDON', drainDuration: null, authorizationRef: 'kernel-default' },
    },
  ],
])('rejects termination with %s', async (_, termination) => {
  adapter.mockImplementation(terminationResponse(termination))
  await expect(getDurableRun(run.runId)).rejects.toThrow()
})

it.each([
  [
    'numeric duration',
    { mode: 'BOUNDED_DRAIN', drainDuration: 30, authorizationRef: 'host-policy-v1' },
  ],
  ['missing duration', { mode: 'WAIT_CONFIRMED', authorizationRef: 'kernel-default' }],
])('rejects a termination policy with %s', async (_, policy) => {
  adapter.mockImplementation(terminationResponse({ ...failedTermination, policy }))
  await expect(getDurableRun(run.runId)).rejects.toThrow()
})

it.each(['9007199254740993', '9223372036854775807'])(
  'round-trips control revision %s through actual Axios JSON transforms',
  async (revision) => {
    const response = { ...run, control: { state: 'ACTIVE', revision } }
    adapter.mockImplementation(async (config: InternalAxiosRequestConfig) => ({
      data: JSON.stringify(response),
      status: 200,
      statusText: 'OK',
      headers: { 'content-type': 'application/json' },
      config,
    }))

    const current = await getDurableRun(run.runId)
    expect(current.control.revision).toBe(revision)
    expect(current.activeWork.waits).toBe(0)
    await controlDurableRun(current.runId, 'pause', current.control.revision, 'reviewed')

    const request = adapter.mock.calls[1]![0] as InternalAxiosRequestConfig
    expect(request.url).toBe(`/api/durable/runs/${run.runId}/pause`)
    expect(JSON.parse(request.data as string)).toEqual({
      expectedControlRevision: revision,
      reason: 'reviewed',
    })
  }
)
