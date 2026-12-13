import { webcrypto } from 'node:crypto'

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import apiClient from '@/shared/api/client'
import { routeBucket } from '@/shared/api/mockAsyncLedger'
import {
  getAsyncInvocation,
  getAsyncInvocationDocument,
  getAsyncInvocationHealth,
  listAsyncInvocationAttempts,
  listAsyncInvocations,
  requeueAsyncInvocation,
  requeueAsyncInvocationDeadLetters,
  submitAsyncInvocation,
} from '@/shared/api/processes'

import { listLogs, purgeLogs } from '../logs'
import { mockLogs } from '../mockLogData'
import {
  getExecutionTrends,
  getMetrics,
  getRecentErrors,
  getTopProcesses,
  getVersionDistribution,
} from '../monitoring'

vi.mock('@/shared/api/client', () => ({ default: { get: vi.fn(), post: vi.fn() } }))
vi.mock('@/shared/config/buildConfig', () => ({
  isOperateMockMode: () => true,
  isStandaloneMode: () => true,
}))

const code = 'payment-process-tbbpm'
const paramsJson = '{"total":1.00000000000000001,"id":9007199254740993}'

describe('standalone execution evidence', () => {
  beforeEach(() => {
    vi.stubGlobal('crypto', webcrypto)
    vi.useFakeTimers({ now: Date.now() })
  })
  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
    expect(apiClient.get).not.toHaveBeenCalled()
    expect(apiClient.post).not.toHaveBeenCalled()
  })

  it('seeds payment aliases with the same bucket as live admissions', async () => {
    const payments = mockLogs.filter(
      (log) =>
        log.processCode === code &&
        log.routeAlias === 'production' &&
        /^(payment|demo)-[0-9]+$/.test(log.invocationId ?? '')
    )
    expect(payments.find((log) => log.invocationId === 'payment-0')?.effectiveVersion).toBe('2.0.0')
    expect(
      payments.filter(
        (log) => log.invocationId?.startsWith('payment-') && log.effectiveVersion === '2.0.1'
      )
    ).toHaveLength(24)
    for (const log of payments) {
      const bucket = await routeBucket(code, 'production', '2.0.1', log.invocationId!)
      expect(log.effectiveVersion, log.invocationId).toBe(bucket < 2000 ? '2.0.1' : '2.0.0')
    }
  })

  it('uses the same successful invocation in the ledger, logs, trend, metrics and version stats', async () => {
    const invocationId = 'case-1'
    const request = { invocationId, routing: { version: '2.0.1' }, paramsJson }
    const before = await getMetrics()
    await Promise.all([submitAsyncInvocation(code, request), submitAsyncInvocation(code, request)])
    const after = await getMetrics()
    expect(after.totalExecutions).toBe(before.totalExecutions + 1)
    expect(after.successExecutions).toBe(before.successExecutions + 1)
    expect((await listAsyncInvocations()).data[0].invocationId).toBe(invocationId)
    const { data } = await listLogs({ invocationId })
    expect(data).toHaveLength(1)
    expect(data[0]).toMatchObject({
      invocationId,
      status: 'success',
      processCode: code,
      effectiveVersion: '2.0.1',
      traceId: (await getAsyncInvocation(invocationId)).traceId,
    })
    const trends = await getExecutionTrends({ timeRange: '24h' })
    expect(trends.reduce((sum, point) => sum + point.executions, 0)).toBe(after.totalExecutions)
    expect((await getTopProcesses()).reduce((sum, item) => sum + item.executionCount, 0)).toBe(
      after.totalExecutions
    )
    expect((await getVersionDistribution()).reduce((sum, item) => sum + item.executions, 0)).toBe(
      after.totalExecutions
    )
  })

  it('retains a failed attempt and frozen alias choice through redrive, replay and purge', async () => {
    const invocationId = 'case-2'
    const request = {
      invocationId,
      routing: { alias: 'production', routingKey: 'order-5' },
      paramsJson,
    }
    const before = await getMetrics()
    await submitAsyncInvocation(code, request, { timeout: true })
    expect((await getMetrics()).failedExecutions).toBe(before.failedExecutions + 1)
    expect((await getRecentErrors())[0]).toMatchObject({
      processCode: code,
      errorCode: 'EXECUTION_TIMEOUT',
    })
    expect(await getAsyncInvocation(invocationId)).toMatchObject({
      status: 'dead_letter',
      routing: { effectiveVersion: '2.0.1', target: 'CANDIDATE', routeRevision: '8' },
    })
    vi.advanceTimersByTime(100)
    await requeueAsyncInvocation(invocationId, 0)
    await expect(requeueAsyncInvocation(invocationId, 0)).rejects.toThrow('conflict')
    const replay = await submitAsyncInvocation(code, request, { timeout: true })
    expect(replay.json).toContain('"params":' + paramsJson)
    const { data } = await listLogs({ invocationId })
    expect(data.map((log) => log.status)).toEqual(['success', 'failed'])
    expect(data[0].traceId).not.toBe(data[1].traceId)
    expect(data.every((log) => log.effectiveVersion === '2.0.1' && log.routeRevision === '8')).toBe(
      true
    )
    const backup = mockLogs.slice()
    try {
      await purgeLogs({ before: data[0].endTime })
      expect((await getMetrics()).totalExecutions).toBe(1)
      expect(await getRecentErrors()).toEqual([])
      expect((await getAsyncInvocationDocument(invocationId)).json).toBe(replay.json)
      expect((await listAsyncInvocationAttempts(invocationId)).data).toHaveLength(2)
    } finally {
      mockLogs.splice(0, mockLogs.length, ...backup)
    }
  })

  it('finishes batch redrive only for matching generations and reduces dead letters', async () => {
    const invocationId = 'order-async-42'
    const previous = await getAsyncInvocationHealth()
    const result = await requeueAsyncInvocationDeadLetters({
      invocations: [
        { invocationId, expectedRedriveCount: 0 },
        { invocationId: 'demo-016', expectedRedriveCount: 2 },
      ],
    })
    expect(result).toEqual({
      requeuedInvocationIds: [invocationId],
      conflictedInvocationIds: ['demo-016'],
    })
    expect((await getAsyncInvocationHealth()).deadLetterCount).toBe(previous.deadLetterCount - 1)
    expect((await listLogs({ invocationId })).total).toBe(2)
    expect((await getAsyncInvocation(invocationId)).status).toBe('succeeded')
  })

  it('selects the stable cohort and rejects nonexistent publications or aliases without logging a success', async () => {
    const invocationId = 'case-3'
    await submitAsyncInvocation(code, {
      invocationId,
      routing: { alias: 'production', routingKey: 'order-0' },
    })
    expect((await getAsyncInvocation(invocationId)).routing).toMatchObject({
      target: 'STABLE',
      effectiveVersion: '2.0.0',
    })
    const before = await getMetrics()
    await expect(
      submitAsyncInvocation(code, { invocationId: 'missing', routing: { version: '404' } })
    ).rejects.toThrow()
    await expect(
      submitAsyncInvocation(code, { invocationId: 'missing', routing: { alias: 'unknown' } })
    ).rejects.toThrow()
    expect((await getMetrics()).totalExecutions).toBe(before.totalExecutions)
    await expect(getAsyncInvocation('missing')).rejects.toThrow('not found')
  })
})
