import { Form } from 'antd'
import { useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { controlDurableRun, resolveDurableEffect, type DurableWork } from '@/shared/api/durable'
import { requireObjectJson } from '@/shared/api/executionJson'

import type { useDurableRunData } from './useDurableRunData'

export function useDurableRunOperations(
  runId: string,
  detail: ReturnType<typeof useDurableRunData>
) {
  const { t } = useTranslation()
  const { run, generation, load, setError } = detail
  const [operation, setOperation] = useState<'pause' | 'resume' | 'cancel' | DurableWork['effect']>(
    undefined
  )
  const [busy, setBusy] = useState(false)
  const [form] = Form.useForm<{ reason: string; decision: string; result: string }>()
  const mutation = useRef(false)
  const formIdentity = useRef<string | null>(null)
  const operationIdentity = operation
    ? typeof operation === 'string'
      ? JSON.stringify([runId, 'control', operation, run?.control.revision])
      : JSON.stringify([runId, 'effect', operation.effectId, operation.reviewRevision])
    : null
  useLayoutEffect(() => {
    if (formIdentity.current === operationIdentity) return
    formIdentity.current = operationIdentity
    if (operationIdentity !== null) form.resetFields()
  }, [form, operationIdentity])
  const operate = async () => {
    if (!run || !operation || mutation.current) return
    const current = generation.current
    mutation.current = true
    setBusy(true)
    try {
      const values = await form.validateFields()
      if (typeof operation === 'string') {
        await controlDurableRun(runId, operation, run.control.revision, values.reason)
      } else {
        const resultJson = requireObjectJson(
          values.decision === 'CONFIRM_SUCCEEDED' ? values.result || '{}' : '{}',
          t('durable.objectParams')
        )
        await resolveDurableEffect(runId, operation.effectId, {
          expectedReviewRevision: operation.reviewRevision,
          decision: values.decision,
          reason: values.reason,
          resultJson,
        })
      }
      if (current === generation.current) {
        setOperation(undefined)
        form.resetFields()
        await load()
      }
    } catch (failure) {
      if (current === generation.current)
        setError(failure instanceof Error ? failure.message : t('durable.requiredFields'))
    } finally {
      mutation.current = false
      setBusy(false)
    }
  }
  return { operation, setOperation, busy, form, operate }
}
