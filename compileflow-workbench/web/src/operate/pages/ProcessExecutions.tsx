import { Alert, Button, Checkbox, Form, Space, Typography } from 'antd'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useSearchParams } from 'react-router-dom'

import { invocationLedgerPath, invocationLogsPath } from '@/operate/components/executionLinks'
import { ExecutionInputFields } from '@/operate/components/ExecutionRouteFields'
import type { AsyncInvocationDocument } from '@/shared/api/asyncInvocationDocument'
import { requireObjectJson } from '@/shared/api/executionJson'
import { getAsyncInvocationDocument, submitAsyncInvocation } from '@/shared/api/processes'
import CodeBlock from '@/shared/components/CodeBlock'
import { DataPageShell } from '@/shared/components/page'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import type { AsyncInvocationResponse } from '@/shared/contracts'
import { toError } from '@/shared/errors'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { createRandomUuid } from '@/shared/identifiers'
import { createDurableRunPath, createOperateProcessPath } from '@/shared/navigation/routes'

import styles from './ProcessExecutions.module.css'

type ExecutionValues = {
  processCode: string
  selector: 'version' | 'alias'
  target: string
  paramsJson: string
  timeout?: boolean
}

type Observation = {
  invocationId: string
  document?: AsyncInvocationDocument
  error?: string
}

function ExecutionForm({
  processCode,
  version,
  alias,
  enabled,
  onSubmit,
}: {
  processCode: string | null
  version: string | null
  alias: string | null
  enabled: boolean
  onSubmit: (values: ExecutionValues) => Promise<void>
}) {
  const { t } = useTranslation()
  return (
    <Form<ExecutionValues>
      layout="vertical"
      initialValues={{
        processCode: processCode ?? (isStandaloneMode() ? 'order-approval-bpmn' : ''),
        selector: alias ? 'alias' : 'version',
        target: version ?? alias ?? (isStandaloneMode() && !processCode ? '1.2.0' : ''),
        paramsJson: '{}',
      }}
      onFinish={(values) => void onSubmit(values)}
    >
      <ExecutionInputFields parameterName="paramsJson" rows={10} />
      <div className={styles.submit}>
        {isStandaloneMode() && (
          <Form.Item name="timeout" valuePropName="checked">
            <Checkbox>{t('executions.simulateTimeout')}</Checkbox>
          </Form.Item>
        )}
        <Button type="primary" htmlType="submit" disabled={!enabled}>
          {t('executions.submit')}
        </Button>
      </div>
    </Form>
  )
}

function SimulationSummary({ document }: { document: AsyncInvocationDocument }) {
  const { t } = useTranslation()
  const invocation = JSON.parse(document.json) as AsyncInvocationResponse
  const { routing, durationMs, totalAttemptCount, traceId, errorCode } = invocation
  return (
    <>
      <Alert
        showIcon
        type={
          document.status === 'dead_letter'
            ? 'warning'
            : document.status === 'succeeded'
              ? 'success'
              : 'info'
        }
        title={t('executions.simulated')}
        description={
          errorCode === 'EXECUTION_TIMEOUT' ? t('executions.simulateTimeout') : errorCode
        }
      />
      <dl className={styles.facts}>
        <div>
          <dt>{t('monitoring.invocationStatus')}</dt>
          <dd>{t(`monitoring.invocationStatus.${document.status}`)}</dd>
        </div>
        {routing?.alias && (
          <div>
            <dt>{t('logs.routeAlias')}</dt>
            <dd>{routing.alias}</dd>
          </div>
        )}
        <div>
          <dt>{t('logs.effectiveVersion')}</dt>
          <dd>{routing?.effectiveVersion ?? '–'}</dd>
        </div>
        <div>
          <dt>{t('monitoring.invocationAttempts')}</dt>
          <dd>{totalAttemptCount}</dd>
        </div>
        <div>
          <dt>{t('logs.duration')}</dt>
          <dd>{durationMs === undefined ? '–' : durationMs + ' ms'}</dd>
        </div>
      </dl>
      <div className={styles.identity}>
        <span>{t('logs.invocationId')}</span>
        <Typography.Text copyable>{document.invocationId}</Typography.Text>
        {traceId && (
          <>
            <span>{t('logs.traceId')}</span>
            <Typography.Text copyable>{traceId}</Typography.Text>
          </>
        )}
      </div>
      <details className={styles.response}>
        <summary>{t('executions.response')}</summary>
        <CodeBlock code={document.json} language="json" />
      </details>
    </>
  )
}

function InvocationPanel({
  invocationId,
  pendingId,
  current,
  reading,
  onQuery,
  onNew,
}: {
  invocationId: string
  pendingId: string | null
  current: Observation | null
  reading: boolean
  onQuery: () => void
  onNew: () => void
}) {
  const { t } = useTranslation()
  return (
    <>
      {current?.document && (
        <Space wrap>
          <Typography.Title level={3} style={{ margin: 0 }}>
            {current.document.processCode}
          </Typography.Title>
          <Link to={invocationLogsPath(invocationId)}>{t('logs.title')}</Link>
          <Link to={createOperateProcessPath(current.document.processCode)}>
            {t('process.management')}
          </Link>
        </Space>
      )}
      {(!isStandaloneMode() || !current?.document) && (
        <Typography.Text copyable>{invocationId}</Typography.Text>
      )}
      {pendingId === invocationId ? (
        <Alert type="info" title={t('executions.reserved')} />
      ) : current?.document && isStandaloneMode() ? (
        <SimulationSummary document={current.document} />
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
        <Button loading={reading} disabled={pendingId !== null} onClick={onQuery}>
          {t('executions.query')}
        </Button>
        <Button disabled={pendingId !== null} onClick={onNew}>
          {t('executions.new')}
        </Button>
      </Space>
    </>
  )
}

function useProcessExecutionRoute() {
  const [search, setSearch] = useSearchParams()
  const invocationId = search.get('invocationId')
  const processCode = search.get('processCode')
  const version = search.get('version')
  const alias = version === null ? search.get('alias') : null
  const reserve = (id: string, code: string, values: ExecutionValues) =>
    setSearch({
      invocationId: id,
      processCode: code,
      [values.selector]: values.target.trim(),
    })
  const reset = () => {
    const next = new URLSearchParams(search)
    next.delete('invocationId')
    setSearch(next)
  }
  const durablePath = createDurableRunPath({
    code: processCode ?? undefined,
    version: version ?? undefined,
  })
  return { invocationId, processCode, version, alias, reserve, reset, durablePath }
}

function dispatchExecution(
  processCode: string,
  id: string,
  paramsJson: string,
  values: ExecutionValues
) {
  return submitAsyncInvocation(
    processCode,
    {
      invocationId: id,
      routing:
        values.selector === 'version'
          ? { version: values.target.trim() }
          : { alias: values.target.trim() },
      paramsJson,
      maxAttempts: 1,
    },
    ...(values.timeout ? ([{ timeout: true }] as const) : [])
  )
}

function ProcessExecutionWorkspace({
  route,
  canSubmit,
}: {
  route: ReturnType<typeof useProcessExecutionRoute>
  canSubmit: boolean
}) {
  const { t } = useTranslation()
  const { invocationId, processCode, version, alias, reserve, reset } = route
  const [pendingId, setPendingId] = useState<string | null>(null)
  const [observation, setObservation] = useState<Observation | null>(null)
  const [inputError, setInputError] = useState<string | null>(null)
  const [refreshToken, setRefreshToken] = useState(0)
  const [reading, setReading] = useState(false)
  const submitting = useRef(false)
  const activeIdentity = useRef(invocationId)
  const mounted = useRef(false)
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
    if (!invocationId || isCurrentPending) return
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
  }, [invocationId, isCurrentPending, refreshToken])

  const submit = async (values: ExecutionValues) => {
    if (submitting.current || activeIdentity.current || invocationId || !canSubmit) return
    let paramsJson: string
    let id: string
    try {
      paramsJson = requireObjectJson(values.paramsJson || '{}', t('durable.objectParams'))
      id = createRandomUuid()
    } catch (failure) {
      setInputError(toError(failure).message)
      return
    }
    const processCode = values.processCode.trim()
    const isCurrent = () => mounted.current && activeIdentity.current === id
    submitting.current = true
    // Keep the reservation across a fast response and any already queued form validation.
    activeIdentity.current = id
    setPendingId(id)
    setInputError(null)
    setObservation({ invocationId: id })
    // Reservation is local intent, not evidence of Server acceptance.
    if (!isStandaloneMode()) reserve(id, processCode, values)
    try {
      const document = await dispatchExecution(processCode, id, paramsJson, values)
      if (isCurrent()) {
        if (isStandaloneMode()) reserve(id, processCode, values)
        setObservation({ invocationId: id, document })
      }
    } catch (failure) {
      if (isCurrent()) {
        if (isStandaloneMode()) {
          activeIdentity.current = null
          setObservation(null)
          setInputError(toError(failure).message)
        } else {
          setObservation({ invocationId: id, error: toError(failure).message })
        }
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
    reset()
  }

  return (
    <DataPageShell
      title={t('executions.title')}
      subtitle={t(isStandaloneMode() ? 'executions.simulationHint' : 'executions.description')}
      accent="operate"
      actions={
        <Link to={invocationLedgerPath(current?.document?.invocationId)}>
          {t(isStandaloneMode() ? 'executions.demoLedger' : 'executions.ledger')}
        </Link>
      }
    >
      <div className={styles.workspace}>
        {!isStandaloneMode() && (
          <Alert
            type="info"
            title={t('executions.namespace')}
            description={t('executions.attempts')}
          />
        )}
        {inputError && <Alert type="error" title={inputError} />}
        {invocationId ? (
          <InvocationPanel
            invocationId={invocationId}
            pendingId={pendingId}
            current={current}
            reading={reading}
            onQuery={() => setRefreshToken((token) => token + 1)}
            onNew={newExecution}
          />
        ) : (
          <ExecutionForm
            key={JSON.stringify([processCode, version, alias])}
            processCode={processCode}
            version={version}
            alias={alias}
            enabled={canSubmit && pendingId === null}
            onSubmit={submit}
          />
        )}
      </div>
    </DataPageShell>
  )
}

export default function ProcessExecutions() {
  const { t } = useTranslation()
  usePageTitle('executions.title')
  const { capabilities, error, refresh } = useExecutionCapabilities()
  const route = useProcessExecutionRoute()
  if (capabilities?.target === 'PROCESS') {
    return <ProcessExecutionWorkspace route={route} canSubmit={capabilities.admissionEnabled} />
  }
  return (
    <DataPageShell title={t('executions.title')} accent="operate">
      {capabilities?.target === 'DURABLE' ? (
        <Alert
          type="info"
          title={t('executions.durable')}
          action={<Link to={route.durablePath}>{t('durable.title')}</Link>}
        />
      ) : error ? (
        <Alert
          type="error"
          title={error.message}
          action={<Button onClick={() => void refresh()}>{t('common.retry')}</Button>}
        />
      ) : (
        <Alert type="info" title={t('durable.loadingCapabilities')} />
      )}
    </DataPageShell>
  )
}
