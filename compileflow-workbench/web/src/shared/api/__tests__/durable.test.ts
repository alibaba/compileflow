import { describe, expect, it, vi } from 'vitest'

import apiClient from '@/shared/api/client'
import {
  getDurableRun,
  listDurableTimelineEvents,
  listDurableActiveWork,
  startDurableRun,
} from '@/shared/api/durable'
import activeWorkFixture from '@/shared/contracts/fixtures/durable-active-work.json'
import timelineFixture from '@/shared/contracts/fixtures/durable-timeline.json'

vi.mock('@/shared/api/client', () => ({ default: { get: vi.fn(), post: vi.fn() } }))

describe('Durable transport boundaries', () => {
  it.each([
    { kind: 'WAIT' },
    { kind: 'TIMER' },
    { kind: 'EFFECT' },
    { kind: 'WAIT', timer: { occurrenceSequence: '1' } },
    {
      kind: 'WAIT',
      waitOccurrence: { occurrenceSequence: '1' },
      timer: { occurrenceSequence: '2' },
    },
  ])('rejects missing or contradictory active-work occurrences: %j', async (work) => {
    vi.mocked(apiClient.get).mockResolvedValue({ items: [work], nextCursor: null })
    await expect(listDurableActiveWork('run-1')).rejects.toThrow()
  })

  it.each([
    '00000000-0000-0000-0000-000000000000',
    '12345678-1234-1234-1234-123456789abc',
    'd2b6d81c-d1ea-4c5d-a261-ef92937ec995',
  ])('accepts the normalized Java UUID wire value %s', async (runId) => {
    const response = {
      runId,
      namespace: 'default',
      processCode: 'order',
      status: 'CANCELLED',
      control: { state: 'ACTIVE', revision: '0' },
      activeWork: {
        waits: 0,
        timers: 0,
        effects: 0,
        runningEffects: 0,
        unknownEffects: 0,
        reviewRequiredEffects: 0,
      },
      availableAt: '2026-10-29T00:00:00Z',
      createdAt: '2026-10-29T00:00:00Z',
      updatedAt: '2026-10-29T00:00:00Z',
      completedAt: '2026-10-29T00:00:00Z',
      termination: {
        kind: 'CANCELLED',
        requestedAt: '2026-10-29T00:00:00Z',
        failureCode: null,
        failureMessage: null,
        intentId: runId,
        origin: 'operator',
        policy: { mode: 'WAIT_CONFIRMED', drainDuration: null, authorizationRef: 'operator' },
        drainDeadline: null,
        unresolvedAtSeal: [],
      },
      retry: { attempts: 0, details: { reason: null } },
    }
    vi.mocked(apiClient.get).mockResolvedValue(response)

    await expect(getDurableRun(runId)).resolves.toEqual(response)
  })

  it.each([
    'not-a-uuid',
    '12345678-1234-1234-1234-123456789ab',
    '12345678-1234-1234-1234-123456789abg',
    ' 12345678-1234-1234-1234-123456789abc',
    '12345678-1234-1234-1234-123456789abc ',
    '12345678123412341234123456789abc',
  ])('rejects malformed UUID wire value %s', async (runId) => {
    vi.mocked(apiClient.get).mockResolvedValue({
      runId,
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
      availableAt: '2026-10-29T00:00:00Z',
      createdAt: '2026-10-29T00:00:00Z',
      updatedAt: '2026-10-29T00:00:00Z',
    })

    await expect(getDurableRun(runId)).rejects.toThrow()
  })

  it('consumes the actual Controller/Jackson Timeline response', async () => {
    vi.mocked(apiClient.get).mockResolvedValue(timelineFixture)
    await expect(listDurableTimelineEvents(timelineFixture.runId)).resolves.toEqual({
      runId: timelineFixture.runId,
      snapshotSequence: '1',
      items: [{ sequence: '1', eventCode: 'RUN_CREATED', recordedAt: '2026-10-15T00:00:00Z' }],
      nextCursor: null,
    })
  })

  it('consumes the actual Controller/Jackson Active Work response at the native long boundary', async () => {
    vi.mocked(apiClient.get).mockResolvedValue(activeWorkFixture)
    await expect(listDurableActiveWork('run-1')).resolves.toEqual(activeWorkFixture)
  })

  it('does not retry admission or replace the caller Run ID after a lost response', async () => {
    vi.mocked(apiClient.post).mockReset().mockRejectedValue(new Error('connection lost'))
    const request = {
      runId: 'd2b6d81c-d1ea-4c5d-a261-ef92937ec995',
      processCode: 'order',
      routing: { version: 'v1' },
      paramsJson: '{}',
    }
    await expect(startDurableRun(request)).rejects.toThrow()
    expect(apiClient.post).toHaveBeenCalledExactlyOnceWith(
      '/api/durable/runs',
      '{"runId":"d2b6d81c-d1ea-4c5d-a261-ef92937ec995","processCode":"order","routing":{"version":"v1"},"params":{}}',
      { headers: { 'Content-Type': 'application/json' } }
    )
  })

  const occurrence = {
    elementId: 'charge',
    frontierId: 'root',
    occurrenceSequence: '9007199254740993',
  }
  const createdAt = '2026-10-13T20:30:00Z'
  const effect = {
    ...occurrence,
    effectId: 'effect-1',
    status: 'UNKNOWN',
    dispatchAttempts: 1,
    reconcileAttempts: 0,
    readinessCode: 'RECONCILE_ACTION_NOT_READY',
    reviewRevision: '9007199254740997',
  }

  it('validates and preserves the declared Wait, Timer and Effect evidence', async () => {
    const items = [
      { kind: 'WAIT', waitOccurrence: { ...occurrence, createdAt, event: 'reviewed' } },
      { kind: 'TIMER', timer: { ...occurrence, createdAt, dueAt: createdAt } },
      { kind: 'EFFECT', effect },
    ]
    vi.mocked(apiClient.get).mockResolvedValue({ items, nextCursor: null })
    await expect(listDurableActiveWork('run-1')).resolves.toEqual({ items, nextCursor: null })
  })

  it.each([
    { kind: 'WAIT', waitOccurrence: { ...occurrence, createdAt, frontierId: undefined } },
    { kind: 'TIMER', timer: { ...occurrence, createdAt } },
    { kind: 'EFFECT', effect: { ...effect, dispatchAttempts: -1 } },
    { kind: 'EFFECT', effect: { ...effect, reconcileAttempts: '0' } },
    { kind: 'EFFECT', effect: { ...effect, readinessCode: 'REVIEW_REQUIRED' } },
    { kind: 'EFFECT', effect: { ...effect, status: 'INVENTED' } },
  ])('rejects invalid execution evidence: %j', async (item) => {
    vi.mocked(apiClient.get).mockResolvedValue({ items: [item], nextCursor: null })
    await expect(listDurableActiveWork('run-1')).rejects.toThrow()
  })

  it('preserves the uncertainty timestamp independently of the Effect queue status', async () => {
    const unknownSince = '2026-10-13T20:30:00Z'
    const effects = [undefined, unknownSince].map((since, index) => ({
      kind: 'EFFECT',
      effect: {
        effectId: `effect-${index}`,
        occurrenceSequence: String(index + 1),
        elementId: 'charge',
        frontierId: 'root',
        dispatchAttempts: 1,
        reconcileAttempts: 0,
        status: 'PENDING',
        reviewRevision: '0',
        ...(since === undefined ? {} : { unknownSince: since }),
      },
    }))
    vi.mocked(apiClient.get).mockResolvedValue({ items: effects, nextCursor: null })

    const result = await listDurableActiveWork('run-1')

    expect(result.items[0]?.effect).not.toHaveProperty('unknownSince')
    expect(result.items[1]?.effect?.unknownSince).toBe(unknownSince)
  })

  it.each(['unknownSince', 'reviewRequiredAt', 'reviewReason'])(
    'rejects explicit null for the omitted-when-absent Effect field %s',
    async (field) => {
      vi.mocked(apiClient.get).mockResolvedValue({
        items: [
          {
            kind: 'EFFECT',
            effect: {
              effectId: 'effect-1',
              occurrenceSequence: '1',
              elementId: 'charge',
              frontierId: 'root',
              dispatchAttempts: 1,
              reconcileAttempts: 0,
              status: 'PENDING',
              reviewRevision: '0',
              [field]: null,
            },
          },
        ],
        nextCursor: null,
      })
      await expect(listDurableActiveWork('run-1')).rejects.toThrow()
    }
  )
})
