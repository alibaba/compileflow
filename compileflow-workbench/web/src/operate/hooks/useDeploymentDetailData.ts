import { App } from 'antd'
import type { MessageInstance } from 'antd/es/message/interface'
import type { TFunction } from 'i18next'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'

import {
  abortCanary,
  evaluateCanaryHealth,
  getDeployment,
  listDeploymentEvents,
  getDeploymentRoute,
  promoteCanary,
  rollbackDeployment,
  retireDeploymentAlias,
  updateCanaryWeightBps,
} from '@/operate/api/deployments'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import type {
  CanaryHealthEvaluationResponse,
  Deployment,
  DeploymentEventListResponse,
  DeploymentRoute,
} from '@/shared/contracts'
import { toError } from '@/shared/errors'
import { createUniqueId } from '@/shared/identifiers'
import { createLogger } from '@/shared/logging/logger'

const logger = createLogger('DeploymentDetail')

export type DeploymentAction =
  'update-canary' | 'evaluate-health' | 'promote' | 'restore-baseline' | 'retire-alias'

function canRestoreBaseline(
  deployment: Deployment,
  route: DeploymentRoute | undefined,
  message: MessageInstance,
  t: TFunction
): boolean {
  if (route?.revision !== deployment.routeRevision) {
    message.error(t('deployment.routeSuperseded'))
    return false
  }
  if (deployment.baselineVersion) return true

  const isCanaryInProgress = deployment.status === 'in_progress'
  message.error(
    t(isCanaryInProgress ? 'deployment.abortMissingBaseline' : 'deployment.rollbackMissingBaseline')
  )
  return false
}

type DeploymentEventHistory = {
  deploymentId: string | undefined
  generation: number
  page: DeploymentEventListResponse
}

function emptyEventHistory(generation: number, deploymentId?: string): DeploymentEventHistory {
  return { deploymentId, generation, page: { data: [], hasMore: false, nextAfterSequence: null } }
}

function useDeploymentDetailState(id: string | undefined, message: MessageInstance, t: TFunction) {
  const [deployment, setDeployment] = useState<Deployment | null>(null)
  const [eventHistory, setEventHistory] = useState(() => emptyEventHistory(0))
  const [loadingMoreEvents, setLoadingMoreEvents] = useState(false)
  const eventPageRequest = useRef<object | null>(null)
  const [route, setRoute] = useState<DeploymentRoute>()
  const [health, setHealth] = useState<CanaryHealthEvaluationResponse>()
  const [loadState, setLoadState] = useState<'loading' | 'ready' | 'error'>('loading')
  const [canaryValue, setCanaryValue] = useState(1_000)
  const loadGeneration = useRef(0)
  const loadedId = useRef<string | undefined>(undefined)

  const loadDetail = useCallback(
    async (showLoading = true) => {
      const generation = ++loadGeneration.current
      setHealth(undefined)
      eventPageRequest.current = null
      setLoadingMoreEvents(false)
      if (!id) {
        loadedId.current = undefined
        setDeployment(null)
        setEventHistory(emptyEventHistory(generation))
        setRoute(undefined)
        setHealth(undefined)
        setLoadState('ready')
        return
      }
      if (showLoading) {
        setLoadState('loading')
        if (loadedId.current !== id) {
          loadedId.current = id
          setDeployment(null)
          setEventHistory(emptyEventHistory(generation, id))
          setRoute(undefined)
          setHealth(undefined)
        }
      }
      try {
        const current = await getDeployment(id)
        const [history, currentRoute] = await Promise.all([
          listDeploymentEvents(id),
          getDeploymentRoute(current.processCode, current.alias),
        ])
        if (generation !== loadGeneration.current) return
        setDeployment(current)
        setEventHistory({ deploymentId: id, generation, page: history })
        setRoute(currentRoute)
        if (current.canaryWeightBps != null) setCanaryValue(current.canaryWeightBps)
        setLoadState('ready')
      } catch (error) {
        if (generation !== loadGeneration.current) return
        setLoadState('error')
        logger.error('Failed to load deployment detail', toError(error), { deploymentId: id })
        message.error(t('deployment.loadDetailError'))
      }
    },
    [id, message, t]
  )

  useEffect(() => {
    void loadDetail()
    return () => {
      loadGeneration.current += 1
      eventPageRequest.current = null
    }
  }, [loadDetail])

  const loadMoreEvents = useCallback(async () => {
    const { page, generation, deploymentId } = eventHistory
    const cursor = page.nextAfterSequence
    if (
      !id ||
      deploymentId !== id ||
      generation !== loadGeneration.current ||
      !page.hasMore ||
      cursor == null ||
      eventPageRequest.current
    )
      return
    const request = {}
    eventPageRequest.current = request
    setLoadingMoreEvents(true)
    try {
      const next = await listDeploymentEvents(id, { afterSequence: cursor })
      if (generation !== loadGeneration.current) return
      setEventHistory((current) =>
        current === eventHistory
          ? { ...current, page: { ...next, data: [...page.data, ...next.data] } }
          : current
      )
    } catch (error) {
      if (generation !== loadGeneration.current) return
      logger.error('Failed to load deployment events', toError(error), { deploymentId: id })
      message.error(t('deployment.loadDetailError'))
    } finally {
      if (eventPageRequest.current === request) {
        eventPageRequest.current = null
        setLoadingMoreEvents(false)
      }
    }
  }, [eventHistory, id, message, t])

  const applyMutation = useCallback(
    async (updated: Deployment) => {
      const generation = ++loadGeneration.current
      eventPageRequest.current = null
      setLoadingMoreEvents(false)
      setDeployment(updated)
      setHealth(undefined)
      if (updated.canaryWeightBps != null) setCanaryValue(updated.canaryWeightBps)
      try {
        const [history, currentRoute] = await Promise.all([
          listDeploymentEvents(updated.id),
          getDeploymentRoute(updated.processCode, updated.alias),
        ])
        if (generation !== loadGeneration.current) return
        setEventHistory({ deploymentId: updated.id, generation, page: history })
        setRoute(currentRoute)
      } catch (error) {
        if (generation !== loadGeneration.current) return
        // Existing pages remain valid for this append-only history when a refresh fails.
        setEventHistory((current) =>
          current.deploymentId === updated.id ? { ...current, generation } : current
        )
        logger.warn('Deployment changed but related detail could not be refreshed', {
          deploymentId: updated.id,
          error: toError(error).message,
        })
        message.warning(t('deployment.partialRefresh'))
      }
    },
    [message, t]
  )

  return {
    applyMutation,
    canaryValue,
    deployment,
    events: eventHistory.page.data,
    hasMoreEvents:
      eventHistory.deploymentId === id &&
      eventHistory.generation === loadGeneration.current &&
      eventHistory.page.hasMore,
    health,
    loadDetail,
    loadMoreEvents,
    loadingMoreEvents,
    loadState,
    route,
    setCanaryValue,
    setHealth,
  }
}

function useDeploymentActionLifetime(
  id: string | undefined,
  setAction: (action: DeploymentAction | undefined) => void
) {
  const selection = useMemo(() => ({ active: true }), [id])
  const currentSelection = useRef(selection)
  currentSelection.current = selection
  const actionGeneration = useRef(0)
  const mutationInFlightFor = useRef(new Set<string>())

  useEffect(() => {
    selection.active = true
    setAction(undefined)
    return () => {
      selection.active = false
    }
  }, [selection, setAction])

  return useCallback(
    (action: DeploymentAction) => {
      // The callback captures a selection lifetime, so A -> B -> A cannot revive it.
      if (!id || !selection.active || currentSelection.current !== selection) return undefined
      // A read-only evaluation may supersede another evaluation, but it must
      // never invalidate the receipt of an already admitted state change.
      if (mutationInFlightFor.current.has(id)) return undefined
      const mutation = action !== 'evaluate-health'
      if (mutation) mutationInFlightFor.current.add(id)
      const generation = ++actionGeneration.current
      setAction(action)
      const isCurrent = () =>
        selection.active &&
        currentSelection.current === selection &&
        generation === actionGeneration.current
      return {
        isCurrent,
        finish: () => {
          if (mutation) mutationInFlightFor.current.delete(id)
          if (isCurrent()) setAction(undefined)
        },
      }
    },
    [id, selection, setAction]
  )
}

type MutationNotice = {
  success: string
  failure: string
  log: string
}

function useDeploymentMutationRunner(
  id: string | undefined,
  beginAction: ReturnType<typeof useDeploymentActionLifetime>,
  state: ReturnType<typeof useDeploymentDetailState>,
  message: MessageInstance,
  t: TFunction
) {
  const { applyMutation, loadDetail } = state

  return useCallback(
    async (
      action: Exclude<DeploymentAction, 'evaluate-health'>,
      request: () => Promise<Deployment>,
      notice: MutationNotice,
      preflight?: () => boolean
    ): Promise<Deployment | undefined> => {
      const lifetime = beginAction(action)
      if (!lifetime) return undefined
      const { isCurrent, finish } = lifetime
      try {
        if (preflight && !preflight()) return undefined
        const updated = await request()
        if (!isCurrent()) return undefined
        await applyMutation(updated)
        if (!isCurrent()) return undefined
        message.success(t(notice.success))
        return updated
      } catch (error) {
        if (!isCurrent()) return undefined
        logger.error(notice.log, toError(error), { deploymentId: id })
        message.error(t(notice.failure))
        await loadDetail(false)
        return undefined
      } finally {
        finish()
      }
    },
    [applyMutation, beginAction, id, loadDetail, message, t]
  )
}

function getRetirementRoute(
  deployment: Deployment | null,
  route: DeploymentRoute | undefined
): DeploymentRoute | undefined {
  if (
    !deployment ||
    !route?.stableVersion ||
    route.candidateVersion ||
    route.revision !== deployment.routeRevision ||
    deployment.status === 'in_progress'
  ) {
    return undefined
  }
  return route
}

export function useDeploymentDetailData(id: string | undefined, t: TFunction) {
  const { message }: { message: MessageInstance } = App.useApp()
  const state = useDeploymentDetailState(id, message, t)
  const { canaryValue, deployment, loadDetail, loadState, route, setHealth } = state
  const [action, setAction] = useState<DeploymentAction>()
  const rollbackIntents = useRef(new Map<string, string>())
  const retirementIntents = useRef(new Map<string, string>())
  const beginAction = useDeploymentActionLifetime(id, setAction)
  const runMutation = useDeploymentMutationRunner(id, beginAction, state, message, t)
  const retirementRoute = getRetirementRoute(deployment, route)
  const evaluatedDeployment = state.health?.deployment
  const health =
    evaluatedDeployment?.id &&
    evaluatedDeployment.revision &&
    evaluatedDeployment.routeRevision &&
    evaluatedDeployment.id === deployment?.id &&
    evaluatedDeployment.revision === deployment.revision &&
    evaluatedDeployment.routeRevision === deployment.routeRevision &&
    evaluatedDeployment.routeRevision === route?.revision
      ? state.health
      : undefined

  const updateCanary = useCallback(async () => {
    if (!id || !deployment) return
    await runMutation(
      'update-canary',
      () => updateCanaryWeightBps(id, canaryValue, deployment.revision),
      {
        success: isStandaloneMode() ? 'deployment.demoCanaryUpdated' : 'deployment.canaryUpdated',
        failure: 'deployment.canaryUpdateError',
        log: 'Failed to update canary weight',
      }
    )
  }, [canaryValue, deployment, id, runMutation])

  const evaluateHealth = useCallback(async () => {
    if (!id) return
    const lifetime = beginAction('evaluate-health')
    if (!lifetime) return
    const { isCurrent, finish } = lifetime
    setHealth(undefined)
    try {
      const evaluated = await evaluateCanaryHealth(id)
      if (!isCurrent()) return
      setHealth(evaluated)
    } catch (error) {
      if (!isCurrent()) return
      logger.error('Failed to evaluate canary health', toError(error), { deploymentId: id })
      message.error(t('deployment.healthEvaluationError'))
    } finally {
      finish()
    }
  }, [beginAction, id, message, setHealth, t])

  const promote = useCallback(async () => {
    if (!id || !deployment) return undefined
    return runMutation('promote', () => promoteCanary(id, deployment.revision), {
      success: 'deployment.canaryPromoted',
      failure: 'deployment.canaryPromoteError',
      log: 'Failed to promote canary',
    })
  }, [deployment, id, runMutation])

  const restoreBaseline = useCallback(async () => {
    if (!id || !deployment) return undefined
    const isCanaryInProgress = deployment.status === 'in_progress'
    return runMutation(
      'restore-baseline',
      async () => {
        if (isCanaryInProgress) {
          return abortCanary(id, deployment.revision, 'Operator restored the stable version')
        }
        const intent = `${id}\u0000${deployment.routeRevision}`
        const idempotencyKey = rollbackIntents.current.get(intent) ?? createUniqueId()
        rollbackIntents.current.set(intent, idempotencyKey)
        const updated = await rollbackDeployment(id, deployment.routeRevision, idempotencyKey)
        rollbackIntents.current.delete(intent)
        return updated
      },
      {
        success: isCanaryInProgress ? 'deployment.abortSuccess' : 'deployment.rollbackSuccess',
        failure: isCanaryInProgress ? 'error.abortFailed' : 'error.rollbackFailed',
        log: 'Failed to restore deployment baseline',
      },
      () => canRestoreBaseline(deployment, route, message, t)
    )
  }, [deployment, id, message, route, runMutation, t])

  const retireAlias = useCallback(async () => {
    if (!id || !deployment || !retirementRoute) return undefined
    return runMutation(
      'retire-alias',
      async () => {
        const intent = `${id}\u0000${retirementRoute.revision}`
        const key = retirementIntents.current.get(intent) ?? createUniqueId()
        retirementIntents.current.set(intent, key)
        const retired = await retireDeploymentAlias(
          deployment.processCode,
          deployment.alias,
          retirementRoute.revision,
          key
        )
        retirementIntents.current.delete(intent)
        return retired
      },
      {
        success: 'deployment.retireSuccess',
        failure: 'deployment.retireError',
        log: 'Failed to retire Alias',
      }
    )
  }, [deployment, id, retirementRoute, runMutation])

  return {
    action,
    canaryValue,
    canRetireAlias: retirementRoute != null,
    deployment,
    evaluateHealth,
    events: state.events,
    hasMoreEvents: state.hasMoreEvents,
    health,
    loadMoreEvents: state.loadMoreEvents,
    loadingMoreEvents: state.loadingMoreEvents,
    loadError: loadState === 'error',
    loading: loadState === 'loading',
    promote,
    restoreBaseline,
    retireAlias,
    reload: loadDetail,
    route,
    setCanaryValue: state.setCanaryValue,
    updateCanary,
  }
}
