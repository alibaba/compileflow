import { Alert, Button, Form, Input, Radio, Space, Typography } from 'antd'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useSearchParams } from 'react-router-dom'

import type { AsyncInvocationDocument } from '@/shared/api/asyncInvocationDocument'
import { requireObjectJson } from '@/shared/api/executionJson'
import { getAsyncInvocationDocument, submitAsyncInvocation } from '@/shared/api/processes'
import CodeBlock from '@/shared/components/CodeBlock'
import { DataPageShell } from '@/shared/components/page'
import { toError } from '@/shared/errors'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { ROUTES } from '@/shared/navigation/routes'

type ExecutionValues = {
  processCode: string
  selector: 'version' | 'alias'
  target: string
  paramsJson: string
}

type Observation = {
  invocationId: string
  document?: AsyncInvocationDocument
  error?: string
}

function ExecutionForm({
  processCode,
  version,
  enabled,
  onSubmit,
}: {
  processCode: string | null
  version: string | null
  enabled: boolean
  onSubmit: (values: ExecutionValues) => Promise<void>
}) {
  const { t } = useTranslation()
  return (
    <Form<ExecutionValues>
      layout="vertical"
      initialValues={{
        processCode: processCode ?? '',
        selector: 'version',
        target: version ?? '',
        paramsJson: '{}',
      }}
      onFinish={(values) => void onSubmit(values)}
    >
      <Form.Item
        name="processCode"
        label={t('durable.code')}
        rules={[{ required: true, whitespace: true }]}
      >
        <Input />
      </Form.Item>
      <Form.Item name="selector" label={t('durable.selector')} rules={[{ required: true }]}>
        <Radio.Group>
          <Radio value="version">{t('durable.version')}</Radio>
          <Radio value="alias">Alias</Radio>
        </Radio.Group>
      </Form.Item>
      <Form.Item
        name="target"
        label={t('durable.target')}
        rules={[{ required: true, whitespace: true }]}
      >
        <Input />
      </Form.Item>
      <Form.Item name="paramsJson" label={t('durable.params')}>
        <Input.TextArea rows={6} spellCheck={false} />
      </Form.Item>
      <Button type="primary" htmlType="submit" disabled={!enabled}>
        {t('executions.submit')}
      </Button>
    </Form>
  )
}

function InvocationPanel({
  invocationId,
  pendingId,
  current,
  reading,
  isProcess,
  onQuery,
  onNew,
}: {
  invocationId: string
  pendingId: string | null
  current: Observation | null
  reading: boolean
  isProcess: boolean
  onQuery: () => void
  onNew: () => void
}) {
  const { t } = useTranslation()
  return (
    <>
      <Typography.Text copyable>{invocationId}</Typography.Text>
      {pendingId === invocationId ? (
        <Alert type="info" title={t('executions.reserved')} />
      ) : current?.document ? (
        <>
          <Alert
            type={current.document.status === 'dead_letter' ? 'warning' : 'info'}
            title={t('executions.observed')}
            description={t(`monitoring.invocationStatus.${current.document.status}`)}
          />
          <CodeBlock code={current.document.json} language="json" />
        </>
      ) : (
        <Alert type="warning" title={t('executions.unknown')} />
      )}
      {current?.error && (
        <Alert type="warning" title={t('executions.readFailed')} description={current.error} />
      )}
      <Space wrap>
        <Button loading={reading} disabled={!isProcess || pendingId !== null} onClick={onQuery}>
          {t('executions.query')}
        </Button>
        <Button disabled={pendingId !== null} onClick={onNew}>
          {t('executions.new')}
        </Button>
      </Space>
    </>
  )
}

export default function ProcessExecutions() {
  const { t } = useTranslation()
  usePageTitle('executions.title')
  const { capabilities, error: capabilityError, refresh } = useExecutionCapabilities()
  const [search, setSearch] = useSearchParams()
  const invocationId = search.get('invocationId')
  const [pendingId, setPendingId] = useState<string | null>(null)
  const [observation, setObservation] = useState<Observation | null>(null)
  const [inputError, setInputError] = useState<string | null>(null)
  const [refreshToken, setRefreshToken] = useState(0)
  const [reading, setReading] = useState(false)
  const submitting = useRef(false)
  const activeIdentity = useRef(invocationId)
  const mounted = useRef(false)
  const isProcess = capabilities?.target === 'PROCESS'
  const canSubmit = isProcess && Boolean(capabilities?.admissionEnabled)
  const isCurrentPending = pendingId !== null && pendingId === invocationId
  const current = observation?.invocationId === invocationId ? observation : null

  useLayoutEffect(() => {
    activeIdentity.current = invocationId
  }, [invocationId])

  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
    }
  }, [])

  useEffect(() => {
    if (!isProcess || !invocationId || isCurrentPending) return
    const controller = new AbortController()
    setReading(true)
    void getAsyncInvocationDocument(invocationId, controller.signal)
      .then((document) => {
        if (!controller.signal.aborted) setObservation({ invocationId, document })
      })
      .catch((failure: unknown) => {
        if (controller.signal.aborted) return
        setObservation((previous) => ({
          invocationId,
          document: previous?.invocationId === invocationId ? previous.document : undefined,
          error: toError(failure).message,
        }))
      })
      .finally(() => {
        if (!controller.signal.aborted) setReading(false)
      })
    return () => controller.abort()
  }, [invocationId, isProcess, isCurrentPending, refreshToken])

  const submit = async (values: ExecutionValues) => {
    if (submitting.current || activeIdentity.current || invocationId || !canSubmit) return
    let paramsJson: string
    try {
      paramsJson = requireObjectJson(values.paramsJson || '{}', t('durable.objectParams'))
    } catch (failure) {
      setInputError(toError(failure).message)
      return
    }
    const id = crypto.randomUUID()
    const processCode = values.processCode.trim()
    submitting.current = true
    // Keep the reservation across a fast response and any already queued form validation.
    activeIdentity.current = id
    setPendingId(id)
    setInputError(null)
    setObservation({ invocationId: id })
    // Reservation is local intent, not evidence of Server acceptance.
    setSearch({ invocationId: id, processCode })
    try {
      const document = await submitAsyncInvocation(processCode, {
        invocationId: id,
        routing:
          values.selector === 'version'
            ? { version: values.target.trim() }
            : { alias: values.target.trim() },
        paramsJson,
        maxAttempts: 1,
      })
      if (mounted.current && activeIdentity.current === id) {
        setObservation({ invocationId: id, document })
      }
    } catch (failure) {
      if (mounted.current && activeIdentity.current === id) {
        setObservation({ invocationId: id, error: toError(failure).message })
      }
    } finally {
      submitting.current = false
      if (mounted.current) setPendingId(null)
    }
  }

  const newExecution = () => {
    if (submitting.current) return
    activeIdentity.current = null
    setObservation(null)
    setInputError(null)
    const processCode = search.get('processCode')
    setSearch(processCode ? { processCode } : {})
  }

  return (
    <DataPageShell
      title={t('executions.title')}
      subtitle={t('executions.description')}
      accent="operate"
      actions={<Link to={ROUTES.OPERATE_MONITORING}>{t('executions.ledger')}</Link>}
    >
      <Space orientation="vertical" style={{ width: '100%' }}>
        <Alert
          type="info"
          title={t('executions.namespace')}
          description={t('executions.attempts')}
        />
        {capabilityError && (
          <Alert
            type="error"
            title={capabilityError.message}
            action={<Button onClick={() => void refresh()}>{t('common.retry')}</Button>}
          />
        )}
        {!capabilities && !capabilityError && (
          <Alert type="info" title={t('durable.loadingCapabilities')} />
        )}
        {capabilities?.target === 'DURABLE' && (
          <Alert
            type="info"
            title={t('executions.durable')}
            action={<Link to={ROUTES.OPERATE_DURABLE_RUNS}>{t('durable.title')}</Link>}
          />
        )}
        {inputError && <Alert type="error" title={inputError} />}
        {invocationId ? (
          <InvocationPanel
            invocationId={invocationId}
            pendingId={pendingId}
            current={current}
            reading={reading}
            isProcess={isProcess}
            onQuery={() => setRefreshToken((token) => token + 1)}
            onNew={newExecution}
          />
        ) : (
          <ExecutionForm
            processCode={search.get('processCode')}
            version={search.get('version')}
            enabled={canSubmit && pendingId === null}
            onSubmit={submit}
          />
        )}
      </Space>
    </DataPageShell>
  )
}
