import { Alert, Button, Input, Space, Typography } from 'antd'
import { useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import { startDurablePreview } from '@/shared/api/durable'
import type { ExecutionCapabilities } from '@/shared/api/execution'
import { requireObjectJson } from '@/shared/api/executionJson'
import type { ProcessModelType } from '@/shared/contracts'
import { toError } from '@/shared/errors'
import { createRandomUuid } from '@/shared/identifiers'
import { ROUTES } from '@/shared/navigation/routes'

interface Props {
  capabilities: ExecutionCapabilities
  processCode?: string
  modelType?: ProcessModelType
  flowXml?: string
  paramsJson: string
  onParamsJsonChange: (value: string) => void
}

export function DurablePreviewSection({
  capabilities,
  processCode,
  modelType,
  flowXml,
  paramsJson,
  onParamsJsonChange,
}: Props) {
  const { t } = useTranslation()
  const [runId, setRunId] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const inFlight = useRef(false)
  const [error, setError] = useState<string | null>(null)
  const [accepted, setAccepted] = useState(false)
  const canStart = capabilities.previewEnabled && capabilities.admissionEnabled
  const availabilityMessage = !capabilities.previewEnabled
    ? 'durable.previewDisabled'
    : capabilities.admissionEnabled
      ? 'durable.previewExplanation'
      : 'durable.previewAdmissionDisabled'
  const submit = async () => {
    if (!canStart || inFlight.current || runId || !processCode || !modelType || !flowXml) return
    let id: string
    try {
      requireObjectJson(paramsJson, t('durable.objectParams'))
      id = createRandomUuid()
    } catch (failure) {
      setError(toError(failure).message)
      return
    }
    // Keep this identity visible even when HTTP times out or the draft changes.
    setRunId(id)
    setBusy(true)
    inFlight.current = true
    setError(null)
    try {
      await startDurablePreview({
        runId: id,
        code: processCode,
        modelType,
        xml: flowXml,
        paramsJson,
      })
      setAccepted(true)
    } catch (failure) {
      setError(toError(failure).message)
    } finally {
      setBusy(false)
      inFlight.current = false
    }
  }
  return (
    <Space orientation="vertical" style={{ width: '100%' }}>
      <Alert
        type={canStart ? 'info' : 'warning'}
        title={t('durable.previewTitle')}
        description={t(availabilityMessage)}
      />
      <Input.TextArea
        aria-label={t('durable.params')}
        value={paramsJson}
        onChange={(event) => onParamsJsonChange(event.target.value)}
        rows={5}
      />
      {error && (
        <Alert
          type="error"
          title={error}
          description={runId ? t('durable.ambiguous') : undefined}
        />
      )}
      {runId && (
        <Typography.Paragraph>
          {t(accepted ? 'durable.accepted' : 'durable.reserved')}{' '}
          <Link to={`${ROUTES.OPERATE_DURABLE_RUNS}?runId=${encodeURIComponent(runId)}`}>
            {runId}
          </Link>
        </Typography.Paragraph>
      )}
      <Button
        type="primary"
        loading={busy}
        disabled={!canStart || !!runId || !processCode || !modelType || !flowXml}
        onClick={() => void submit()}
      >
        {t('durable.startPreview')}
      </Button>
      {runId && !busy && (
        <Button
          onClick={() => {
            setRunId(null)
            setAccepted(false)
            setError(null)
          }}
        >
          {t('durable.newRun')}
        </Button>
      )}
    </Space>
  )
}
