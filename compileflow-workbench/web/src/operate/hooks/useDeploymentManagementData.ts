import { App } from 'antd'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import {
  abortCanary,
  getDeploymentRoute,
  listDeployments,
  rollbackDeployment,
} from '@/operate/api/deployments'
import type { Deployment, DeploymentListParams } from '@/shared/contracts'
import { createUniqueId } from '@/shared/identifiers'

export interface UseDeploymentManagementDataResult {
  deployments: Deployment[]
  error: boolean
  loading: boolean
  hasMore: boolean
  loadMore: () => void
  queryReady: boolean
  reload: () => void
  handleRestoreBaseline: (id: string) => void
}

type DeploymentQuery = Pick<DeploymentListParams, 'keyword' | 'alias' | 'status'>

function isCurrentAction(
  mounted: boolean,
  generation: number,
  currentGeneration: number,
  queryGeneration: number,
  currentQueryGeneration: number
): boolean {
  return mounted && generation === currentGeneration && queryGeneration === currentQueryGeneration
}

function useRestoreBaselineAction(
  deployments: Deployment[],
  reload: () => Promise<void>,
  requestGeneration: { current: number },
  setLoading: (loading: boolean) => void
): (id: string) => void {
  const { message, modal } = App.useApp()
  const { t } = useTranslation()
  const rollbackIntents = useRef(new Map<string, string>())
  const actionGeneration = useRef(0)
  const mutationInFlight = useRef(false)
  const mounted = useRef(true)
  const reloadRef = useRef(reload)
  reloadRef.current = reload

  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
      actionGeneration.current += 1
    }
  }, [])

  useEffect(() => {
    // A filter change retires its preflight, while a submitted command keeps its lock.
    if (mutationInFlight.current) return
    actionGeneration.current += 1
    setLoading(false)
  }, [reload, setLoading])

  return useCallback(
    (id: string) => {
      if (mutationInFlight.current) return
      const deployment = deployments.find((item) => item.id === id)
      if (!deployment?.baselineVersion) return
      const generation = ++actionGeneration.current
      const queryGeneration = requestGeneration.current
      void (async () => {
        try {
          setLoading(true)
          const route = await getDeploymentRoute(deployment.processCode, deployment.alias)
          if (
            !isCurrentAction(
              mounted.current,
              generation,
              actionGeneration.current,
              queryGeneration,
              requestGeneration.current
            )
          )
            return
          if (!route || route.revision !== deployment.routeRevision) {
            message.warning(t('deployment.routeChanged'))
            await reloadRef.current()
            return
          }
          const isCanaryInProgress = deployment.status === 'in_progress'
          modal.confirm({
            title: t(isCanaryInProgress ? 'deployment.abortConfirm' : 'deployment.rollbackConfirm'),
            content: t(
              isCanaryInProgress ? 'deployment.abortWarning' : 'deployment.rollbackWarning'
            ),
            okButtonProps: { danger: true },
            onOk: async () => {
              if (
                !isCurrentAction(
                  mounted.current,
                  generation,
                  actionGeneration.current,
                  queryGeneration,
                  requestGeneration.current
                )
              ) {
                return
              }
              const mutationGeneration = ++actionGeneration.current
              mutationInFlight.current = true
              setLoading(true)
              try {
                if (isCanaryInProgress) {
                  await abortCanary(id, deployment.revision, 'Operator restored the stable version')
                } else {
                  const intent = `${id}\u0000${deployment.routeRevision}`
                  const idempotencyKey = rollbackIntents.current.get(intent) ?? createUniqueId()
                  rollbackIntents.current.set(intent, idempotencyKey)
                  await rollbackDeployment(id, deployment.routeRevision, idempotencyKey)
                  rollbackIntents.current.delete(intent)
                }
                if (!mounted.current || mutationGeneration !== actionGeneration.current) return
                message.success(
                  t(isCanaryInProgress ? 'deployment.abortSuccess' : 'deployment.rollbackSuccess')
                )
                await reloadRef.current()
              } catch {
                if (!mounted.current || mutationGeneration !== actionGeneration.current) return
                message.error(t(isCanaryInProgress ? 'error.abortFailed' : 'error.rollbackFailed'))
              } finally {
                mutationInFlight.current = false
                if (mounted.current && mutationGeneration === actionGeneration.current) {
                  setLoading(false)
                }
              }
            },
          })
        } catch {
          if (!mounted.current || generation !== actionGeneration.current) return
          message.error(t('error.loadFailed'))
        } finally {
          if (mounted.current && generation === actionGeneration.current) setLoading(false)
        }
      })()
    },
    [deployments, message, modal, requestGeneration, setLoading, t]
  )
}

export function useDeploymentManagementData(
  query: DeploymentQuery = {}
): UseDeploymentManagementDataResult {
  const [deployments, setDeployments] = useState<Deployment[]>([])
  const [listLoading, setListLoading] = useState(true)
  const [actionLoading, setActionLoading] = useState(false)
  const [error, setError] = useState(false)
  const [nextCursor, setNextCursor] = useState<string | null>(null)
  const queryKey = JSON.stringify([
    query.keyword ?? null,
    query.alias ?? null,
    query.status ?? null,
  ])
  const renderedQueryKey = useRef(queryKey)
  const queryEpoch = useRef(0)
  if (renderedQueryKey.current !== queryKey) {
    renderedQueryKey.current = queryKey
    queryEpoch.current += 1
  }
  const [loadedQueryEpoch, setLoadedQueryEpoch] = useState(-1)
  const requestGeneration = useRef(0)
  const loadMoreInFlight = useRef(false)
  const loading = listLoading || actionLoading
  const queryReady = loadedQueryEpoch === queryEpoch.current

  const reload = useCallback(async () => {
    loadMoreInFlight.current = false
    const generation = ++requestGeneration.current
    const epoch = queryEpoch.current
    try {
      setListLoading(true)
      setError(false)
      const response = await listDeployments({ ...query, limit: 100 })
      if (generation === requestGeneration.current) {
        setDeployments(response.deployments)
        setNextCursor(response.nextCursor)
        setLoadedQueryEpoch(epoch)
      }
    } catch {
      if (generation !== requestGeneration.current) return
      setError(true)
    } finally {
      if (generation === requestGeneration.current) setListLoading(false)
    }
  }, [query.alias, query.keyword, query.status])

  useEffect(() => {
    setDeployments([])
    setNextCursor(null)
    void reload()
    return () => {
      requestGeneration.current += 1
    }
  }, [reload])

  const loadMore = useCallback(() => {
    if (!queryReady || !nextCursor || loading || error || loadMoreInFlight.current) return
    loadMoreInFlight.current = true
    const generation = ++requestGeneration.current
    void (async () => {
      try {
        setListLoading(true)
        setError(false)
        const response = await listDeployments({ ...query, cursor: nextCursor, limit: 100 })
        if (generation !== requestGeneration.current) return
        setDeployments((current) => [...current, ...response.deployments])
        setNextCursor(response.nextCursor)
      } catch {
        if (generation !== requestGeneration.current) return
        setError(true)
      } finally {
        if (generation === requestGeneration.current) {
          loadMoreInFlight.current = false
          setListLoading(false)
        }
      }
    })()
  }, [error, loading, nextCursor, query.alias, query.keyword, query.status, queryReady])

  const handleRestoreBaseline = useRestoreBaselineAction(
    deployments,
    reload,
    requestGeneration,
    setActionLoading
  )

  return {
    deployments,
    error,
    loading,
    hasMore: nextCursor !== null,
    loadMore,
    queryReady,
    reload,
    handleRestoreBaseline,
  }
}
