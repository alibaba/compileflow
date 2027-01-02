import { act, renderHook, waitFor } from '@testing-library/react'
import type { MessageInstance } from 'antd/es/message/interface'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import {
  abortCanary,
  evaluateCanaryHealth,
  getDeployment,
  listDeploymentEvents,
  getDeploymentRoute,
  promoteCanary,
  retireDeploymentAlias,
  rollbackDeployment,
  updateCanaryWeightBps,
} from '@/operate/api/deployments'
import { useDeploymentDetailData } from '@/operate/hooks/useDeploymentDetailData'
import type {
  CanaryHealthEvaluationResponse,
  Deployment,
  DeploymentEvent,
  DeploymentEventListResponse,
  DeploymentRoute,
} from '@/shared/contracts'
import i18n from '@/shared/i18n'

vi.mock('@/operate/api/deployments', () => ({
  abortCanary: vi.fn(),
  evaluateCanaryHealth: vi.fn(),
  getDeployment: vi.fn(),
  listDeploymentEvents: vi.fn(),
  getDeploymentRoute: vi.fn(),
  promoteCanary: vi.fn(),
  retireDeploymentAlias: vi.fn(),
  rollbackDeployment: vi.fn(),
  updateCanaryWeightBps: vi.fn(),
}))

const message: MessageInstance = {
  error: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
  info: vi.fn(),
  loading: vi.fn(),
  open: vi.fn(),
  destroy: vi.fn(),
  context: null as unknown,
} as unknown as MessageInstance

vi.mock('antd', async (importOriginal) => {
  const actual = await importOriginal<typeof import('antd')>()
  return {
    ...actual,
    App: {
      ...actual.App,
      useApp: () => ({ message }),
    },
  }
})

const canary: Deployment = {
  id: 'rollout-2',
  processCode: 'order.approve',
  version: 'v2',
  baselineVersion: 'v1',
  alias: 'production',
  operation: 'deploy',
  status: 'in_progress',
  strategy: 'canary',
  canaryWeightBps: 5_000,
  revision: '1',
  baseRouteRevision: '1',
  routeRevision: '2',
  createdAt: '2026-08-02T00:00:00Z',
  createdBy: 'operator',
}

const route: DeploymentRoute = {
  processCode: canary.processCode,
  alias: canary.alias,
  stableVersion: 'v1',
  candidateVersion: 'v2',
  candidateWeightBps: 5_000,
  revision: '2',
  updatedBy: 'operator',
  updatedAt: Date.parse(canary.createdAt),
}

const started: DeploymentEvent = {
  id: '1',
  sequence: '1',
  type: 'CANARY_STARTED',
  fromPhase: null,
  toPhase: 'in_progress',
  targetWeightBps: 5000,
  actor: 'operator',
  reason: null,
  timestamp: canary.createdAt,
}

function eventPage(
  data: DeploymentEvent[],
  nextAfterSequence: string | null = null
): DeploymentEventListResponse {
  return { data, hasMore: nextAfterSequence != null, nextAfterSequence }
}

const translate = i18n.t.bind(i18n)

function renderDetail() {
  return renderHook(() => useDeploymentDetailData(canary.id, translate))
}

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (error: Error) => void
  const promise = new Promise<T>((accept, fail) => {
    resolve = accept
    reject = fail
  })
  return { promise, resolve, reject }
}

function healthResult(deployment = canary): CanaryHealthEvaluationResponse {
  return {
    deployment,
    metricsScope: 'workbench_server',
    metricsSource: 'execution_logs',
    decision: 'healthy',
    reason: 'Canary metrics are within configured thresholds.',
    canary: { version: 'v2', samples: 20, failures: 0, errorRate: 0, p95DurationMs: 15 },
    baseline: { version: 'v1', samples: 20, failures: 0, errorRate: 0, p95DurationMs: 16 },
    thresholds: {
      lookbackMs: 600_000,
      minCanarySamples: 20,
      maxCanaryErrorRate: 0.05,
      maxCanaryP95Ms: 0,
    },
  }
}

describe('useDeploymentDetailData', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(getDeployment).mockResolvedValue(canary)
    vi.mocked(listDeploymentEvents).mockResolvedValue(eventPage([started]))
    vi.mocked(getDeploymentRoute).mockResolvedValue(route)
  })

  it.each([
    ['COMMITTED', 'deployment.commitPending'],
    ['UNKNOWN', 'deployment.commitUnknown'],
    ['NOT_COMMITTED', 'deployment.canaryPromoteError'],
  ] as const)(
    'reports %s after a promotion and reloads authoritative state',
    async (outcome, key) => {
      vi.mocked(promoteCanary).mockRejectedValue({
        isAxiosError: true,
        response: {
          status: 503,
          data: {
            title: 'Convergence',
            detail: 'Runtime not ready',
            commitOutcome: outcome,
          },
        },
      })
      const { result } = renderDetail()
      await waitFor(() => expect(result.current.deployment).toEqual(canary))
      await act(async () => {
        await result.current.promote()
      })
      expect(getDeploymentRoute).toHaveBeenCalledTimes(2)
      expect(listDeploymentEvents).toHaveBeenCalledTimes(2)
      expect(promoteCanary).toHaveBeenCalledOnce()
      if (outcome === 'NOT_COMMITTED') expect(message.error).toHaveBeenCalledWith(translate(key))
      else {
        expect(message.warning).toHaveBeenCalledWith(translate(key))
        expect(message.error).not.toHaveBeenCalled()
      }
    }
  )

  it('retires only the observed stable Alias and retains its request key across an uncertain response', async () => {
    const revision = '9007199254740993'
    const stable: Deployment = {
      ...canary,
      status: 'completed',
      strategy: 'all_at_once',
      canaryWeightBps: undefined,
      routeRevision: revision,
    }
    const live: DeploymentRoute = {
      ...route,
      revision,
      stableVersion: 'v2',
      candidateVersion: undefined,
      candidateWeightBps: undefined,
    }
    const retired: Deployment = {
      ...stable,
      id: 'retired',
      operation: 'retire',
      version: undefined,
      routeRevision: '9007199254740994',
    }
    vi.mocked(getDeployment).mockResolvedValue(stable)
    vi.mocked(getDeploymentRoute).mockResolvedValue(live)
    vi.mocked(retireDeploymentAlias).mockRejectedValueOnce(new Error('response lost'))
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.loading).toBe(false))
    await act(async () => {
      await result.current.retireAlias()
    })
    const first = vi.mocked(retireDeploymentAlias).mock.calls[0]
    expect(first).toEqual([stable.processCode, stable.alias, revision, expect.any(String)])
    vi.mocked(retireDeploymentAlias).mockResolvedValueOnce(retired)
    vi.mocked(getDeploymentRoute).mockResolvedValue({
      ...live,
      revision: retired.routeRevision,
      stableVersion: undefined,
    })
    await act(async () => {
      await result.current.retireAlias()
    })
    expect(retireDeploymentAlias).toHaveBeenNthCalledWith(2, ...first)
    expect(result.current.deployment).toEqual(retired)
    expect(result.current.route?.stableVersion).toBeUndefined()
    await act(async () => {
      await result.current.retireAlias()
    })
    expect(retireDeploymentAlias).toHaveBeenCalledTimes(2)
  })

  it('does not retire an Alias during an active canary', async () => {
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.loading).toBe(false))
    await act(async () => {
      await result.current.retireAlias()
    })
    expect(retireDeploymentAlias).not.toHaveBeenCalled()
  })

  it('loads one page at a time with an exact cursor and coalesces repeated clicks', async () => {
    const first = { ...started, id: '9223372036854775806', sequence: '9007199254740993' }
    const second = { ...started, id: '9223372036854775807', sequence: '9007199254740994' }
    const pending = deferred<DeploymentEventListResponse>()
    vi.mocked(listDeploymentEvents)
      .mockResolvedValueOnce(eventPage([first], first.sequence))
      .mockReturnValueOnce(pending.promise)
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.hasMoreEvents).toBe(true))
    expect(listDeploymentEvents).toHaveBeenCalledOnce()

    let firstClick!: Promise<void>, repeatedClick!: Promise<void>
    act(() => {
      firstClick = result.current.loadMoreEvents()
      repeatedClick = result.current.loadMoreEvents()
    })
    expect(listDeploymentEvents).toHaveBeenCalledTimes(2)
    expect(listDeploymentEvents).toHaveBeenLastCalledWith(canary.id, {
      afterSequence: '9007199254740993',
    })
    expect(result.current.events).toEqual([first])
    await act(async () => {
      pending.resolve(eventPage([second]))
      await Promise.all([firstClick, repeatedClick])
    })
    expect(result.current.events).toEqual([first, second])
    expect(result.current.hasMoreEvents).toBe(false)
    expect(result.current.loadingMoreEvents).toBe(false)
    await act(async () => {
      await result.current.loadMoreEvents()
    })
    expect(listDeploymentEvents).toHaveBeenCalledTimes(2)
  })

  it('keeps previously read pages and retries the same cursor when loading more fails', async () => {
    const second = { ...started, id: '2', sequence: '2' }
    vi.mocked(listDeploymentEvents)
      .mockResolvedValueOnce(eventPage([started], '1'))
      .mockRejectedValueOnce(new Error('temporary history failure'))
      .mockResolvedValueOnce(eventPage([second]))
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.hasMoreEvents).toBe(true))
    await act(async () => {
      await result.current.loadMoreEvents()
    })
    expect(result.current.events).toEqual([started])
    expect(result.current.hasMoreEvents).toBe(true)
    expect(result.current.loadingMoreEvents).toBe(false)
    await act(async () => {
      await result.current.loadMoreEvents()
    })
    expect(result.current.events).toEqual([started, second])
    expect(vi.mocked(listDeploymentEvents).mock.calls.slice(1)).toEqual([
      [canary.id, { afterSequence: '1' }],
      [canary.id, { afterSequence: '1' }],
    ])
  })

  it.each(['reload', 'mutation'] as const)(
    'does not append an old page or clear a newer request after %s',
    async (operation) => {
      const previous = deferred<DeploymentEventListResponse>()
      const current = deferred<DeploymentEventListResponse>()
      const second = { ...started, id: '2', sequence: '2' }
      const stale = { ...started, id: '3', sequence: '3' }
      vi.mocked(listDeploymentEvents)
        .mockResolvedValueOnce(eventPage([started], '1'))
        .mockReturnValueOnce(previous.promise)
        .mockResolvedValueOnce(eventPage([started], '1'))
        .mockReturnValueOnce(current.promise)
      vi.mocked(updateCanaryWeightBps).mockResolvedValue({ ...canary, revision: '2' })
      const { result } = renderDetail()
      await waitFor(() => expect(result.current.hasMoreEvents).toBe(true))
      let oldRequest!: Promise<void>, newRequest!: Promise<void>
      act(() => {
        oldRequest = result.current.loadMoreEvents()
      })
      await act(async () => {
        if (operation === 'reload') await result.current.reload()
        else await result.current.updateCanary()
      })
      act(() => {
        newRequest = result.current.loadMoreEvents()
      })
      await act(async () => {
        previous.resolve(eventPage([stale]))
        await oldRequest
      })
      expect(result.current.events).toEqual([started])
      expect(result.current.loadingMoreEvents).toBe(true)
      await act(async () => {
        current.resolve(eventPage([second]))
        await newRequest
      })
      expect(result.current.events).toEqual([started, second])
      expect(result.current.loadingMoreEvents).toBe(false)
    }
  )

  it.each([false, true])(
    'ignores an old event page across A to B to A navigation (error=%s)',
    async (fail) => {
      const previous = deferred<DeploymentEventListResponse>()
      const current = deferred<DeploymentEventListResponse>()
      const next = { ...canary, id: 'rollout-3' }
      const second = { ...started, id: '2', sequence: '2' }
      vi.mocked(getDeployment).mockImplementation((id) =>
        Promise.resolve(id === next.id ? next : canary)
      )
      vi.mocked(listDeploymentEvents)
        .mockResolvedValueOnce(eventPage([started], '1'))
        .mockReturnValueOnce(previous.promise)
        .mockResolvedValueOnce(eventPage([]))
        .mockResolvedValueOnce(eventPage([started], '1'))
        .mockReturnValueOnce(current.promise)
      const { result, rerender } = renderHook(({ id }) => useDeploymentDetailData(id, translate), {
        initialProps: { id: canary.id },
      })
      await waitFor(() => expect(result.current.hasMoreEvents).toBe(true))
      const staleCallback = result.current.loadMoreEvents
      let oldRequest!: Promise<void>, newRequest!: Promise<void>
      act(() => {
        oldRequest = result.current.loadMoreEvents()
      })
      rerender({ id: next.id })
      await waitFor(() => expect(result.current.deployment?.id).toBe(next.id))
      rerender({ id: canary.id })
      await waitFor(() => expect(result.current.hasMoreEvents).toBe(true))
      await act(async () => {
        await staleCallback()
      })
      expect(listDeploymentEvents).toHaveBeenCalledTimes(4)
      act(() => {
        newRequest = result.current.loadMoreEvents()
      })
      await act(async () => {
        if (fail) previous.reject(new Error('old selection'))
        else previous.resolve(eventPage([{ ...started, id: '99', sequence: '99' }]))
        await oldRequest
      })
      expect(result.current.events).toEqual([started])
      expect(result.current.loadingMoreEvents).toBe(true)
      expect(message.error).not.toHaveBeenCalled()
      await act(async () => {
        current.resolve(eventPage([second]))
        await newRequest
      })
      expect(result.current.events).toEqual([started, second])
    }
  )

  it('retains readable history and continuation if a mutation refresh fails', async () => {
    const second = { ...started, id: '2', sequence: '2' }
    vi.mocked(listDeploymentEvents)
      .mockResolvedValueOnce(eventPage([started], '1'))
      .mockRejectedValueOnce(new Error('refresh failed'))
      .mockResolvedValueOnce(eventPage([second]))
    vi.mocked(updateCanaryWeightBps).mockResolvedValue({ ...canary, revision: '2' })
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.hasMoreEvents).toBe(true))
    await act(async () => {
      await result.current.updateCanary()
    })
    expect(result.current.events).toEqual([started])
    expect(result.current.hasMoreEvents).toBe(true)
    expect(message.warning).toHaveBeenCalledOnce()
    await act(async () => {
      await result.current.loadMoreEvents()
    })
    expect(result.current.events).toEqual([started, second])
  })

  it('keeps an initial load failure visible and allows retrying it', async () => {
    vi.mocked(getDeployment).mockRejectedValueOnce(new Error('missing deployment'))
    const { result } = renderDetail()

    await waitFor(() => expect(result.current.loadError).toBe(true))
    expect(result.current.deployment).toBeNull()
    expect(message.error).toHaveBeenCalled()

    await act(async () => {
      await result.current.reload()
    })

    await waitFor(() => expect(result.current.loadError).toBe(false))
    expect(result.current.deployment).toEqual(canary)
  })

  it('ignores a slower response after navigating to another deployment', async () => {
    let resolveFirst: (deployment: Deployment) => void = () => undefined
    const first = new Promise<Deployment>((resolve) => {
      resolveFirst = resolve
    })
    const next = { ...canary, id: 'rollout-3', processCode: 'invoice.approve' }
    vi.mocked(getDeployment).mockImplementation((id) =>
      id === canary.id ? first : Promise.resolve(next)
    )
    vi.mocked(listDeploymentEvents).mockResolvedValue(eventPage([]))
    vi.mocked(getDeploymentRoute).mockImplementation((processCode) =>
      Promise.resolve({ ...route, processCode })
    )
    const { result, rerender } = renderHook(
      ({ id }: { id: string }) => useDeploymentDetailData(id, translate),
      { initialProps: { id: canary.id } }
    )

    rerender({ id: next.id })
    await waitFor(() => expect(result.current.deployment).toEqual(next))

    resolveFirst(canary)
    await act(async () => {
      await first
    })

    expect(result.current.deployment).toEqual(next)
  })

  it('does not apply a completed action after navigating to another deployment', async () => {
    let resolvePromotion: (deployment: Deployment) => void = () => undefined
    const promotion = new Promise<Deployment>((resolve) => {
      resolvePromotion = resolve
    })
    const promoted = { ...canary, status: 'completed' as const, revision: '2' }
    const next = { ...canary, id: 'rollout-3', processCode: 'invoice.approve' }
    vi.mocked(promoteCanary).mockReturnValue(promotion)
    vi.mocked(getDeployment).mockImplementation((id) =>
      Promise.resolve(id === next.id ? next : canary)
    )
    vi.mocked(listDeploymentEvents).mockResolvedValue(eventPage([]))
    vi.mocked(getDeploymentRoute).mockImplementation((processCode) =>
      Promise.resolve({ ...route, processCode })
    )
    const { result, rerender } = renderHook(
      ({ id }: { id: string }) => useDeploymentDetailData(id, translate),
      { initialProps: { id: canary.id } }
    )
    await waitFor(() => expect(result.current.deployment).toEqual(canary))

    let pending!: Promise<Deployment | undefined>
    act(() => {
      pending = result.current.promote()
    })
    rerender({ id: next.id })
    await waitFor(() => expect(result.current.deployment).toEqual(next))

    resolvePromotion(promoted)
    await act(async () => {
      await pending
    })

    expect(result.current.deployment).toEqual(next)
    expect(result.current.action).toBeUndefined()
    expect(message.success).not.toHaveBeenCalled()
  })

  it('does not report a completed action after the detail view unmounts', async () => {
    let resolvePromotion: (deployment: Deployment) => void = () => undefined
    const promotion = new Promise<Deployment>((resolve) => {
      resolvePromotion = resolve
    })
    vi.mocked(promoteCanary).mockReturnValue(promotion)
    const { result, unmount } = renderDetail()
    await waitFor(() => expect(result.current.deployment).toEqual(canary))

    let pending!: Promise<Deployment | undefined>
    act(() => {
      pending = result.current.promote()
    })
    unmount()
    resolvePromotion({ ...canary, status: 'completed', revision: '2' })
    await act(async () => {
      await pending
    })

    expect(message.success).not.toHaveBeenCalled()
  })

  it('coalesces repeated deployment mutations while one request is pending', async () => {
    const promotion = deferred<Deployment>()
    vi.mocked(promoteCanary).mockReturnValue(promotion.promise)
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.deployment).toEqual(canary))

    let first!: Promise<Deployment | undefined>
    let second!: Promise<Deployment | undefined>
    act(() => {
      first = result.current.promote()
      second = result.current.promote()
    })
    expect(promoteCanary).toHaveBeenCalledOnce()

    await act(async () => {
      promotion.resolve({ ...canary, status: 'completed', revision: '2' })
      await Promise.all([first, second])
    })
  })

  it('does not let a queued health evaluation supersede an admitted deployment mutation', async () => {
    const promotion = deferred<Deployment>()
    const promoted: Deployment = {
      ...canary,
      status: 'completed',
      revision: '2',
      routeRevision: '3',
    }
    vi.mocked(promoteCanary).mockReturnValue(promotion.promise)
    vi.mocked(evaluateCanaryHealth).mockResolvedValue(healthResult())
    vi.mocked(getDeploymentRoute)
      .mockResolvedValueOnce(route)
      .mockResolvedValue({
        ...route,
        revision: promoted.routeRevision,
        stableVersion: promoted.version,
        candidateVersion: undefined,
      })
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.deployment).toEqual(canary))

    let mutation!: Promise<Deployment | undefined>
    let evaluation!: Promise<void>
    act(() => {
      mutation = result.current.promote()
      evaluation = result.current.evaluateHealth()
    })
    await act(async () => {
      await evaluation
    })
    const actionDuringMutation = result.current.action

    await act(async () => {
      promotion.resolve(promoted)
      expect(await mutation).toEqual(promoted)
    })
    expect(evaluateCanaryHealth).not.toHaveBeenCalled()
    expect(actionDuringMutation).toBe('promote')
    expect(result.current.deployment).toEqual(promoted)
    expect(result.current.route?.revision).toBe(promoted.routeRevision)
    expect(result.current.action).toBeUndefined()
    expect(message.success).toHaveBeenCalledOnce()
  })

  it('supersedes an older read-only evaluation when a mutation is admitted', async () => {
    const evaluation = deferred<CanaryHealthEvaluationResponse>()
    const promoted: Deployment = {
      ...canary,
      status: 'completed',
      revision: '2',
      routeRevision: '3',
    }
    vi.mocked(evaluateCanaryHealth).mockReturnValue(evaluation.promise)
    vi.mocked(promoteCanary).mockResolvedValue(promoted)
    vi.mocked(getDeploymentRoute)
      .mockResolvedValueOnce(route)
      .mockResolvedValue({
        ...route,
        revision: promoted.routeRevision,
      })
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.deployment).toEqual(canary))
    let pending!: Promise<void>
    act(() => {
      pending = result.current.evaluateHealth()
    })
    await act(async () => {
      await result.current.promote()
      evaluation.resolve(healthResult())
      await pending
    })
    expect(result.current.deployment).toEqual(promoted)
    expect(result.current.health).toBeUndefined()
    expect(result.current.action).toBeUndefined()
  })

  it('keeps each deployment locked across A to B to A navigation', async () => {
    const next = { ...canary, id: 'rollout-3', processCode: 'invoice.approve' }
    const firstPromotion = deferred<Deployment>()
    const nextPromotion = deferred<Deployment>()
    vi.mocked(getDeployment).mockImplementation((id) =>
      Promise.resolve(id === next.id ? next : canary)
    )
    vi.mocked(getDeploymentRoute).mockImplementation((processCode) =>
      Promise.resolve({ ...route, processCode })
    )
    vi.mocked(promoteCanary).mockImplementation((id) =>
      id === next.id ? nextPromotion.promise : firstPromotion.promise
    )
    const { result, rerender } = renderHook(
      ({ id }: { id: string }) => useDeploymentDetailData(id, translate),
      { initialProps: { id: canary.id } }
    )
    await waitFor(() => expect(result.current.deployment).toEqual(canary))

    let pendingFirst!: Promise<Deployment | undefined>
    act(() => {
      pendingFirst = result.current.promote()
    })
    rerender({ id: next.id })
    await waitFor(() => expect(result.current.deployment).toEqual(next))

    let pendingNext!: Promise<Deployment | undefined>
    act(() => {
      pendingNext = result.current.promote()
    })
    await act(async () => {
      nextPromotion.resolve({ ...next, status: 'completed', revision: '2' })
      await pendingNext
    })

    rerender({ id: canary.id })
    await waitFor(() => expect(result.current.deployment).toEqual(canary))
    await act(async () => {
      await result.current.promote()
    })
    expect(promoteCanary).toHaveBeenCalledTimes(2)
    expect(promoteCanary).toHaveBeenNthCalledWith(1, canary.id, canary.revision)
    expect(promoteCanary).toHaveBeenNthCalledWith(2, next.id, next.revision)

    await act(async () => {
      firstPromotion.resolve({ ...canary, status: 'completed', revision: '2' })
      await pendingFirst
    })
  })

  it.each(['promote', 'restoreBaseline', 'updateCanary', 'evaluateHealth'] as const)(
    'does not dispatch a stale %s callback after selection changes or unmounts',
    async (action) => {
      const { result, rerender, unmount } = renderHook(
        ({ id }) => useDeploymentDetailData(id, translate),
        { initialProps: { id: canary.id } }
      )
      await waitFor(() => expect(result.current.loading).toBe(false))
      const stale = result.current[action]
      rerender({ id: 'other' })
      await act(async () => {
        await stale()
      })
      unmount()
      await act(async () => {
        await stale()
      })
      expect(promoteCanary).not.toHaveBeenCalled()
      expect(abortCanary).not.toHaveBeenCalled()
      expect(rollbackDeployment).not.toHaveBeenCalled()
      expect(updateCanaryWeightBps).not.toHaveBeenCalled()
      expect(evaluateCanaryHealth).not.toHaveBeenCalled()
    }
  )

  it('ignores old health and old modal callbacks after returning to the same ID', async () => {
    const old = deferred<CanaryHealthEvaluationResponse>()
    const fresh = deferred<CanaryHealthEvaluationResponse>()
    vi.mocked(evaluateCanaryHealth)
      .mockReturnValueOnce(old.promise)
      .mockReturnValueOnce(fresh.promise)
    const { result, rerender } = renderHook(({ id }) => useDeploymentDetailData(id, translate), {
      initialProps: { id: canary.id },
    })
    await waitFor(() => expect(result.current.loading).toBe(false))
    const stalePromote = result.current.promote
    let previous!: Promise<void>, current!: Promise<void>
    act(() => {
      previous = result.current.evaluateHealth()
    })
    rerender({ id: 'other' })
    await waitFor(() => expect(result.current.loading).toBe(false))
    rerender({ id: canary.id })
    await waitFor(() => expect(result.current.loading).toBe(false))
    await act(async () => {
      await stalePromote()
    })
    const staleDispatches = vi.mocked(promoteCanary).mock.calls.length
    act(() => {
      current = result.current.evaluateHealth()
    })
    await act(async () => {
      old.resolve({ ...healthResult(), reason: 'old' })
      await previous
    })
    const observed = { health: result.current.health, action: result.current.action }
    await act(async () => {
      fresh.resolve({ ...healthResult(), reason: 'new' })
      await current
    })
    expect(staleDispatches).toBe(0)
    expect(observed).toEqual({ health: undefined, action: 'evaluate-health' })
    expect(result.current.health?.reason).toBe('new')
  })

  it.each([false, true])(
    'keeps a newer same-selection action active when the older action settles (error=%s)',
    async (fail) => {
      const old = deferred<CanaryHealthEvaluationResponse>()
      const fresh = deferred<CanaryHealthEvaluationResponse>()
      vi.mocked(evaluateCanaryHealth)
        .mockReturnValueOnce(old.promise)
        .mockReturnValueOnce(fresh.promise)
      const { result } = renderDetail()
      await waitFor(() => expect(result.current.loading).toBe(false))
      let previous!: Promise<void>, current!: Promise<void>
      act(() => {
        previous = result.current.evaluateHealth()
      })
      act(() => {
        current = result.current.evaluateHealth()
      })
      await act(async () => {
        if (fail) old.reject(new Error('old request'))
        else old.resolve({ ...healthResult(), reason: 'old' })
        await previous
      })
      const observed = {
        health: result.current.health,
        action: result.current.action,
        errors: vi.mocked(message.error).mock.calls.length,
      }
      await act(async () => {
        fresh.resolve({ ...healthResult(), reason: 'current' })
        await current
      })
      expect(observed).toEqual({ health: undefined, action: 'evaluate-health', errors: 0 })
    }
  )

  it('refreshes the deployment, route, and audit events after promotion', async () => {
    const promoted: Deployment = {
      ...canary,
      status: 'completed',
      canaryWeightBps: undefined,
      revision: '2',
      routeRevision: '3',
      deployedAt: '2026-08-02T00:01:00Z',
    }
    const promotedEvent: DeploymentEvent = {
      ...started,
      id: '2',
      sequence: '2',
      type: 'PROMOTED',
      fromPhase: 'in_progress',
      toPhase: 'completed',
      targetWeightBps: 10_000,
    }
    vi.mocked(promoteCanary).mockResolvedValue(promoted)
    vi.mocked(listDeploymentEvents)
      .mockResolvedValueOnce(eventPage([started]))
      .mockResolvedValueOnce(eventPage([started, promotedEvent]))
    vi.mocked(getDeploymentRoute)
      .mockResolvedValueOnce(route)
      .mockResolvedValueOnce({
        ...route,
        stableVersion: 'v2',
        candidateVersion: undefined,
        candidateWeightBps: undefined,
        revision: '3',
      })
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.deployment).toEqual(canary))

    await act(async () => {
      await result.current.promote()
    })

    expect(promoteCanary).toHaveBeenCalledWith(canary.id, canary.revision)
    expect(result.current.deployment).toEqual(promoted)
    expect(result.current.events).toEqual([started, promotedEvent])
    expect(result.current.route?.stableVersion).toBe('v2')
    expect(message.success).toHaveBeenCalledOnce()
  })

  it('does not restore a baseline after a newer deployment takes ownership of the route', async () => {
    vi.mocked(getDeploymentRoute).mockResolvedValue({ ...route, revision: '3' })
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.route?.revision).toBe('3'))

    await act(async () => {
      await result.current.restoreBaseline()
    })

    expect(rollbackDeployment).not.toHaveBeenCalled()
    expect(message.error).toHaveBeenCalled()
  })

  it('discards previous health evidence while reevaluating and after a failed reevaluation', async () => {
    const refresh = deferred<CanaryHealthEvaluationResponse>()
    vi.mocked(evaluateCanaryHealth)
      .mockResolvedValueOnce(healthResult())
      .mockReturnValueOnce(refresh.promise)
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.deployment).toEqual(canary))
    await act(() => result.current.evaluateHealth())
    expect(result.current.health?.decision).toBe('healthy')

    let pending!: Promise<void>
    act(() => {
      pending = result.current.evaluateHealth()
    })
    const whilePending = result.current.health
    await act(async () => {
      refresh.reject(new Error('metrics unavailable'))
      await pending
    })

    expect(whilePending).toBeUndefined()
    expect(result.current.health).toBeUndefined()
    expect(result.current.action).toBeUndefined()
    expect(message.error).toHaveBeenCalledOnce()
  })

  it('invalidates health evidence when a reload observes a newer deployment revision', async () => {
    vi.mocked(evaluateCanaryHealth).mockResolvedValueOnce(healthResult())
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.deployment).toEqual(canary))
    await act(() => result.current.evaluateHealth())
    const updated = { ...canary, revision: '2', routeRevision: '3', canaryWeightBps: 1_000 }
    vi.mocked(getDeployment).mockResolvedValue(updated)
    vi.mocked(getDeploymentRoute).mockResolvedValue({
      ...route,
      revision: updated.routeRevision,
      candidateWeightBps: updated.canaryWeightBps,
    })

    await act(() => result.current.reload(false))
    const afterReload = result.current.health
    vi.mocked(evaluateCanaryHealth).mockResolvedValueOnce(healthResult(updated))
    await act(() => result.current.evaluateHealth())

    expect(result.current.deployment).toEqual(updated)
    expect(afterReload).toBeUndefined()
    expect(result.current.health).toEqual(healthResult(updated))
  })

  it('rejects late health evidence for the revision that preceded a reload', async () => {
    const evaluation = deferred<CanaryHealthEvaluationResponse>()
    vi.mocked(evaluateCanaryHealth).mockReturnValueOnce(evaluation.promise)
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.deployment).toEqual(canary))
    let pending!: Promise<void>
    act(() => {
      pending = result.current.evaluateHealth()
    })
    const updated = { ...canary, revision: '2', routeRevision: '3' }
    vi.mocked(getDeployment).mockResolvedValue(updated)
    vi.mocked(getDeploymentRoute).mockResolvedValue({ ...route, revision: updated.routeRevision })
    await act(() => result.current.reload(false))
    await act(async () => {
      evaluation.resolve(healthResult())
      await pending
    })

    expect(result.current.deployment).toEqual(updated)
    expect(result.current.health).toBeUndefined()
    expect(result.current.action).toBeUndefined()
  })

  it('keeps the evaluated health evidence with the current canary view', async () => {
    const health = healthResult()
    vi.mocked(evaluateCanaryHealth).mockResolvedValue(health)
    const { result } = renderDetail()
    await waitFor(() => expect(result.current.deployment).toEqual(canary))

    await act(async () => {
      await result.current.evaluateHealth()
    })

    expect(result.current.health).toEqual(health)
  })
})
