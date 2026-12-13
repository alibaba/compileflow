import { beforeEach, describe, expect, it, vi } from 'vitest'

vi.mock('@/shared/config/buildConfig', () => ({
  isStandaloneMode: () => false,
  isOperateMockMode: () => true,
}))

async function createCanary() {
  const api = await import('../deployments')
  const route = { processCode: 'events', alias: 'dev' as const }
  await api.createDeployment({
    ...route,
    version: '1',
    expectedRouteRevision: '0',
    idempotencyKey: 'base',
  })
  const request = {
    ...route,
    version: '2',
    strategy: 'canary' as const,
    canaryWeightBps: 1000,
    expectedRouteRevision: '1',
    idempotencyKey: 'canary',
  }
  const canary = await api.createDeployment(request)
  return { api, canary, request }
}

describe('mock deployment event history', () => {
  beforeEach(() => vi.resetModules())

  it('records the current canary phase and appends weight and promotion transitions', async () => {
    const { api, canary, request } = await createCanary()
    const started = (await api.listDeploymentEvents(canary.id)).data
    expect(started).toEqual([
      expect.objectContaining({
        type: 'CANARY_STARTED',
        fromPhase: null,
        toPhase: 'in_progress',
        targetWeightBps: 1000,
        sequence: '1',
      }),
    ])
    await api.createDeployment(request)
    expect((await api.listDeploymentEvents(canary.id)).data).toEqual(started)
    const weighted = await api.updateCanaryWeightBps(canary.id, 3000, canary.revision)
    await api.promoteCanary(canary.id, weighted.revision)
    const events = (await api.listDeploymentEvents(canary.id)).data
    expect(events[0]).toEqual(started[0])
    expect(events.slice(1)).toEqual([
      expect.objectContaining({
        type: 'CANARY_WEIGHT_UPDATED',
        fromPhase: 'in_progress',
        toPhase: 'in_progress',
        targetWeightBps: 3000,
        sequence: '2',
      }),
      expect.objectContaining({
        type: 'PROMOTED',
        fromPhase: 'in_progress',
        toPhase: 'completed',
        targetWeightBps: 10_000,
        sequence: '3',
      }),
    ])
    expect(new Set(events.map((event) => event.id)).size).toBe(3)
  })

  it('appends abort reason and does not append for rejected stale mutations', async () => {
    const { api, canary } = await createCanary()
    const started = (await api.listDeploymentEvents(canary.id)).data
    await expect(api.abortCanary(canary.id, '0', 'stale')).rejects.toThrow(/revision/i)
    expect((await api.listDeploymentEvents(canary.id)).data).toEqual(started)
    await api.abortCanary(canary.id, canary.revision, 'operator stopped canary')
    expect((await api.listDeploymentEvents(canary.id)).data).toEqual([
      ...started,
      expect.objectContaining({
        type: 'ABORTED',
        fromPhase: 'in_progress',
        toPhase: 'aborted',
        targetWeightBps: 0,
        reason: 'operator stopped canary',
        sequence: '2',
      }),
    ])
  })

  it('returns isolated history copies and seeds existing fixture phase accurately', async () => {
    const { api, canary } = await createCanary()
    const first = (await api.listDeploymentEvents(canary.id)).data
    first[0].reason = 'caller mutation'
    first.length = 0
    expect((await api.listDeploymentEvents(canary.id)).data).toEqual([
      expect.objectContaining({ type: 'CANARY_STARTED', reason: null }),
    ])
    const fixtureHistory = (await api.listDeploymentEvents('deploy-002')).data
    expect(fixtureHistory[fixtureHistory.length - 1]?.toPhase).toBe('in_progress')
    expect((await api.listDeploymentEvents('missing')).data).toEqual([])
  })

  it('records rollback completion once and leaves source history untouched', async () => {
    const { api, canary } = await createCanary()
    const promoted = await api.promoteCanary(canary.id, canary.revision)
    const sourceHistory = (await api.listDeploymentEvents(canary.id)).data
    const rollback = await api.rollbackDeployment(canary.id, promoted.routeRevision, 'rollback')
    const history = (await api.listDeploymentEvents(rollback.id)).data
    expect(history).toEqual([
      expect.objectContaining({ type: 'COMPLETED', toPhase: 'completed', sequence: '1' }),
    ])
    await api.rollbackDeployment(canary.id, promoted.routeRevision, 'rollback')
    expect((await api.listDeploymentEvents(rollback.id)).data).toEqual(history)
    expect((await api.listDeploymentEvents(canary.id)).data).toEqual(sourceHistory)
  })
  it('bounds pages and continues by immutable sequence when new events are appended', async () => {
    const { api, canary } = await createCanary()
    let current = canary
    for (let index = 0; index < 100; index += 1) {
      current = await api.updateCanaryWeightBps(canary.id, 1001 + index, current.revision)
    }
    const first = await api.listDeploymentEvents(canary.id, { limit: 100 })
    expect(first.data).toHaveLength(100)
    expect(first.data[0].sequence).toBe('1')
    expect(first.data[99].sequence).toBe('100')
    expect(first.hasMore).toBe(true)
    expect(first.nextAfterSequence).toBe('100')
    const acrossDigitBoundary = await api.listDeploymentEvents(canary.id, {
      afterSequence: '2',
      limit: 8,
    })
    expect(acrossDigitBoundary.data.map((event) => event.sequence)).toEqual([
      '3',
      '4',
      '5',
      '6',
      '7',
      '8',
      '9',
      '10',
    ])
    expect(acrossDigitBoundary.nextAfterSequence).toBe('10')
    await api.updateCanaryWeightBps(canary.id, 2000, current.revision)
    const last = await api.listDeploymentEvents(canary.id, {
      afterSequence: first.nextAfterSequence ?? undefined,
      limit: 100,
    })
    expect(last.data.map((event) => event.sequence)).toEqual(['101', '102'])
    expect(last.hasMore).toBe(false)
    expect(last.nextAfterSequence).toBeNull()
    expect((await api.listDeploymentEvents(canary.id)).data).toHaveLength(20)
    expect(
      await api.listDeploymentEvents(canary.id, {
        afterSequence: '9223372036854775807',
      })
    ).toEqual({ data: [], hasMore: false, nextAfterSequence: null })
  })

  it('rejects unsupported page sizes and noncanonical cursors in mock mode', async () => {
    const { api, canary } = await createCanary()
    for (const limit of [0, 101, 1.5]) {
      await expect(api.listDeploymentEvents(canary.id, { limit })).rejects.toThrow(/limit/)
    }
    for (const afterSequence of ['-1', '01', ' 1', '9223372036854775808']) {
      await expect(api.listDeploymentEvents(canary.id, { afterSequence })).rejects.toThrow(
        /canonical/
      )
    }
  })
})
