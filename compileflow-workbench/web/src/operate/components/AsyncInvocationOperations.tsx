import { App } from 'antd'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import { requeueAsyncInvocation } from '@/shared/api/processes'
import type { AsyncInvocationRequeueTarget } from '@/shared/contracts'
import { toError } from '@/shared/errors'
import { createLogger } from '@/shared/logging/logger'
import { ROUTES } from '@/shared/navigation/routes'

import { AsyncInvocationDetailDrawer } from './AsyncInvocationDetailDrawer'
import { AsyncInvocationLedger } from './AsyncInvocationLedger'
import { useAsyncInvocationDetail } from './useAsyncInvocationDetail'
import { useAsyncInvocationLedger } from './useAsyncInvocationLedger'

const logger = createLogger('AsyncInvocationOperations')

export interface AsyncInvocationOperationsProps {
  onQueueChanged?: () => Promise<void>
  refreshToken?: number
}

export function AsyncInvocationOperations({
  onQueueChanged,
  refreshToken = 0,
}: AsyncInvocationOperationsProps) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const ledger = useAsyncInvocationLedger(refreshToken)
  const detail = useAsyncInvocationDetail()
  const [requeueing, setRequeueing] = useState(false)
  const [requeueTarget, setRequeueTarget] = useState<AsyncInvocationRequeueTarget | null>(null)
  const requeueInFlight = useRef(false)
  const mounted = useRef(true)

  useEffect(() => {
    mounted.current = true
    if (!requeueInFlight.current) setRequeueing(false)
    return () => {
      mounted.current = false
    }
  }, [])

  const requeueSelected = useCallback(async () => {
    if (!mounted.current || requeueInFlight.current || !requeueTarget) return

    const { invocationId, expectedRedriveCount } = requeueTarget
    requeueInFlight.current = true
    setRequeueing(true)
    setRequeueTarget(null)
    const refresh = async () => {
      const refreshes: Promise<unknown>[] = [
        ledger.loadInvocations(true),
        detail.loadDetail(invocationId),
      ]
      if (onQueueChanged) refreshes.push(onQueueChanged())
      const results = await Promise.allSettled(refreshes)
      if (
        mounted.current &&
        results.some((result) => result.status === 'rejected' || result.value === false)
      ) {
        message.warning(t('monitoring.opsRefreshFailed'))
      }
    }
    try {
      const accepted = await requeueAsyncInvocation(invocationId, expectedRedriveCount)
      if (!mounted.current) return
      detail.replaceSelected(accepted)
      ledger.replaceInvocation(accepted)
      message.success(t('monitoring.invocationRequeued'))

      await refresh()
    } catch (error) {
      if (!mounted.current) return
      logger.error('Failed to requeue async invocation', toError(error), { invocationId })
      message.error(t('monitoring.invocationRequeueFailed'))
      await refresh()
    } finally {
      requeueInFlight.current = false
      if (mounted.current) setRequeueing(false)
    }
  }, [detail, ledger, message, onQueueChanged, requeueTarget, t])

  return (
    <>
      <Link to={ROUTES.OPERATE_EXECUTIONS}>{t('executions.new')}</Link>
      <AsyncInvocationLedger ledger={ledger} onInspect={detail.inspectInvocation} />
      <AsyncInvocationDetailDrawer
        detail={detail}
        requeueing={requeueing}
        requeueTarget={requeueTarget}
        onRequestRequeue={() => {
          const selected = detail.selected
          if (
            !selected ||
            selected.status !== 'dead_letter' ||
            detail.detailLoading ||
            detail.detailError
          )
            return
          setRequeueTarget({
            invocationId: selected.invocationId,
            expectedRedriveCount: selected.redriveCount,
          })
        }}
        onCancelRequeue={() => setRequeueTarget(null)}
        onConfirmRequeue={() => void requeueSelected()}
        onClose={() => {
          setRequeueTarget(null)
          detail.closeDetail()
        }}
      />
    </>
  )
}
