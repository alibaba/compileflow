import { Form } from 'antd'
import { useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { controlDurableRun, resolveDurableEffect, type DurableWork } from '@/shared/api/durable'
import { requireObjectJson } from '@/shared/api/executionJson'

import type { useDurableRunData } from './useDurableRunData'

type ControlAction = 'pause' | 'resume' | 'cancel'
type OperationIntent =
  | { kind: 'control'; runId: string; action: ControlAction; expectedControlRevision: string }
  | { kind: 'effect'; runId: string; effectId: string; expectedReviewRevision: string }

type OperationValues = { reason: string; decision: string; result: string }

async function submitIntent(
  operation: OperationIntent,
  values: OperationValues,
  objectError: string
) {
  if (operation.kind === 'control') {
    return controlDurableRun(
      operation.runId,
      operation.action,
      operation.expectedControlRevision,
      values.reason
    )
  }
  const resultJson = requireObjectJson(
    values.decision === 'CONFIRM_SUCCEEDED' ? values.result || '{}' : '{}',
    objectError
  )
  return resolveDurableEffect(operation.runId, operation.effectId, {
    expectedReviewRevision: operation.expectedReviewRevision,
    decision: values.decision,
    reason: values.reason,
    resultJson,
  })
}

function intentIsCurrent(
  operation: OperationIntent,
  detail: ReturnType<typeof useDurableRunData>
): boolean {
  if (detail.loading || detail.run?.runId !== operation.runId) return false
  if (operation.kind === 'control') {
    const terminal = ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(detail.run.status)
    return (
      !terminal &&
      (operation.action === 'cancel' ||
        operation.expectedControlRevision === detail.run.control.revision)
    )
  }
  if (detail.pageLoading.work || detail.pageErrors.work !== null) return false
  return (
    detail.work?.items.some(
      (row) =>
        row.kind === 'EFFECT' &&
        row.effect.effectId === operation.effectId &&
        row.effect.reviewRevision === operation.expectedReviewRevision &&
        Boolean(row.effect.reviewRequiredAt)
    ) ?? false
  )
}

export function useDurableRunOperations(
  runId: string,
  detail: ReturnType<typeof useDurableRunData>
) {
  const { t } = useTranslation()
  const { run, generation, load, setError } = detail
  const latestDetail = useRef(detail)
  useLayoutEffect(() => {
    latestDetail.current = detail
  }, [detail])
  const [intent, setIntent] = useState<OperationIntent>()
  const operation = intent?.runId === runId ? intent : undefined
  const [busy, setBusy] = useState(false)
  const [form] = Form.useForm<OperationValues>()
  const mutation = useRef(false)
  const formIdentity = useRef<string | null>(null)
  const selection = useMemo(() => ({ active: false }), [runId])
  useLayoutEffect(() => {
    selection.active = true
    setIntent((current) => (current?.runId === runId ? current : undefined))
    return () => {
      selection.active = false
    }
  }, [runId, selection])
  const operationIdentity = operation ? JSON.stringify(operation) : null
  useLayoutEffect(() => {
    if (formIdentity.current === operationIdentity) return
    formIdentity.current = operationIdentity
    if (operationIdentity !== null) form.resetFields()
  }, [form, operationIdentity])

  const setOperation = (target: ControlAction | DurableWork['effect']) => {
    if (!selection.active || mutation.current) return
    if (!target) {
      setIntent(undefined)
      return
    }
    if (!run || run.runId !== runId || detail.loading) return
    // Capture the observed revision when the operator selects the command, not
    // when a later read happens to finish.
    setIntent(
      typeof target === 'string'
        ? { kind: 'control', runId, action: target, expectedControlRevision: run.control.revision }
        : {
            kind: 'effect',
            runId,
            effectId: target.effectId,
            expectedReviewRevision: target.reviewRevision,
          }
    )
  }

  const invalidateIntent = () => {
    setIntent(undefined)
    setError(t('durable.operationViewChanged'))
  }

  const operate = async () => {
    if (!selection.active || !operation || mutation.current) return
    if (!intentIsCurrent(operation, latestDetail.current)) {
      invalidateIntent()
      return
    }
    const current = generation.current
    mutation.current = true
    setBusy(true)
    try {
      const values = await form.validateFields()
      if (!selection.active) return
      if (current !== generation.current || !intentIsCurrent(operation, latestDetail.current)) {
        invalidateIntent()
        return
      }
      await submitIntent(operation, values, t('durable.objectParams'))
      // A read refresh cannot invalidate the receipt of an admitted mutation.
      if (selection.active) {
        setIntent(undefined)
        form.resetFields()
        await load()
      }
    } catch (failure) {
      if (selection.active)
        setError(failure instanceof Error ? failure.message : t('durable.requiredFields'))
    } finally {
      mutation.current = false
      setBusy(false)
    }
  }
  return { operation, setOperation, busy, form, operate }
}
