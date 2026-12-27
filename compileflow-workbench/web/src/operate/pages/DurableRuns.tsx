import { Alert, Button, Form, Input, Select, Space, Table, Tabs, Tag, Typography } from 'antd'
import { type ReactNode, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useNavigate, useSearchParams } from 'react-router-dom'

import {
  DemoRouteFields,
  DemoRunLink,
  DemoControl,
  DemoStatus,
  useDemoText,
} from '@/operate/components/DurableDemo'
import styles from '@/operate/components/DurableDemo.module.css'
import { DurableOutboxPanel } from '@/operate/components/DurableOutboxPanel'
import { DurableRecordList } from '@/operate/components/DurableRecordList'
import { DurableRunDetails } from '@/operate/components/DurableRunDetails'
import { ExecutionInputFields } from '@/operate/components/ExecutionRouteFields'
import { listDurableRuns, startDurableRun, type DurableRun } from '@/shared/api/durable'
import type { ExecutionCapabilities } from '@/shared/api/execution'
import { requireObjectJson } from '@/shared/api/executionJson'
import { DataPageShell } from '@/shared/components/page'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { toError } from '@/shared/errors'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { formatDateTime } from '@/shared/i18n/dateTime'
import { createRandomUuid } from '@/shared/identifiers'
import {
  createDurableRunPath,
  createOperateExecutionPath,
  createOperateProcessPath,
} from '@/shared/navigation/routes'

type StartValues = {
  processCode: string
  selector: 'version' | 'alias'
  target: string
  params: string
}

function StartForm({
  code,
  version,
  busy,
  enabled,
  onStart,
}: {
  code: string
  version: string
  busy: boolean
  enabled: boolean
  onStart: (values: StartValues) => Promise<void>
}) {
  const { t } = useTranslation()
  return (
    <>
      {!isStandaloneMode() && <Typography.Title level={3}>{t('durable.start')}</Typography.Title>}
      <Form<StartValues>
        layout="vertical"
        initialValues={{ processCode: code, selector: 'version', target: version, params: '{}' }}
        onFinish={(values) => void onStart(values)}
      >
        {isStandaloneMode() ? (
          <>
            <DemoRouteFields />
            <Form.Item name="params" label={t('durable.params')}>
              <Input.TextArea rows={4} />
            </Form.Item>
          </>
        ) : (
          <ExecutionInputFields parameterName="params" rows={4} />
        )}
        <Button type="primary" htmlType="submit" loading={busy} disabled={!enabled}>
          {t('durable.start')}
        </Button>
      </Form>
    </>
  )
}

function useRunNavigationScroll(runId: string | null) {
  const previousRunId = useRef(runId)
  useLayoutEffect(() => {
    const changed = previousRunId.current !== runId
    previousRunId.current = runId
    // A new Run replaces the list/form in place. Keep its heading visible;
    // filtering, detail refreshes, and the initial route retain their position.
    if (changed && runId) window.scrollTo({ top: 0, behavior: 'instant' })
  }, [runId])
}

function useDurableRunRoute() {
  const [search, setSearch] = useSearchParams()
  const runId = search.get('runId')
  const code = search.get('code') ?? ''
  const version = search.get('version') ?? ''
  const setCode = (nextCode: string) => {
    const next = new URLSearchParams(search)
    if (nextCode) next.set('code', nextCode)
    else next.delete('code')
    if (nextCode !== code) next.delete('version')
    setSearch(next, { replace: true })
  }
  const reserve = (id: string, values: StartValues) =>
    setSearch({
      runId: id,
      code: values.processCode,
      ...(values.selector === 'version' ? { version: values.target } : {}),
    })
  const back = () => {
    const next = new URLSearchParams(search)
    next.delete('runId')
    setSearch(next)
  }
  return { runId, code, version, setCode, reserve, back }
}

function useDurableRunList(code: string, enabled: boolean) {
  const [items, setItems] = useState<DurableRun[]>([])
  const [cursor, setCursor] = useState<string | null>(null)
  const [status, setStatus] = useState<string>()
  const [pending, setPending] = useState(true)
  const [loaded, setLoaded] = useState(false)
  const [listError, setListError] = useState<string | null>(null)
  const generation = useRef(0)
  const load = useCallback(
    async (next?: string) => {
      if (!enabled) return
      const current = ++generation.current
      setPending(true)
      setListError(null)
      try {
        const page = await listDurableRuns({
          code: code.trim() || undefined,
          statuses: status,
          cursor: next,
        })
        if (current === generation.current) {
          setItems(page.items)
          setCursor(page.nextCursor)
          setLoaded(true)
        }
      } catch (failure) {
        if (current === generation.current) setListError(toError(failure).message)
      } finally {
        if (current === generation.current) setPending(false)
      }
    },
    [code, status, enabled]
  )
  useEffect(() => {
    setItems([])
    setCursor(null)
    setLoaded(false)
    setListError(null)
    if (enabled) void load()
    return () => {
      generation.current += 1
    }
  }, [enabled, load])
  return { items, cursor, status, setStatus, pending, loaded, listError, load }
}

function useRunAdmission(
  { runId, reserve, back }: ReturnType<typeof useDurableRunRoute>,
  capabilities: ExecutionCapabilities | null
) {
  const { t } = useTranslation()
  const [inputError, setInputError] = useState<string | null>(null)
  const [failure, setFailure] = useState<{ runId: string; message: string } | null>(null)
  const [pendingRunId, setPendingRunId] = useState<string | null>(null)
  const admission = useRef(false)
  const activeRunId = useRef(runId)
  const busy = pendingRunId !== null
  const isCurrentPending = pendingRunId !== null && pendingRunId === runId
  const error = runId ? (failure?.runId === runId ? failure.message : null) : inputError

  useLayoutEffect(() => {
    activeRunId.current = runId
  }, [runId])

  const start = async (values: StartValues) => {
    if (
      capabilities?.target !== 'DURABLE' ||
      !capabilities.admissionEnabled ||
      admission.current ||
      activeRunId.current
    )
      return
    let paramsJson: string
    let id: string
    try {
      paramsJson = requireObjectJson(values.params || '{}', t('durable.objectParams'))
      id = createRandomUuid()
    } catch (failure) {
      setInputError(toError(failure).message)
      return
    }
    admission.current = true
    // Retain the reservation across an immediate response and queued form validation.
    activeRunId.current = id
    setPendingRunId(id)
    setInputError(null)
    setFailure(null)
    // The URL retains the identity before the network request; refresh cannot accidentally create a second Run.
    if (!isStandaloneMode()) reserve(id, values)
    try {
      await startDurableRun({
        runId: id,
        processCode: values.processCode,
        routing: { [values.selector]: values.target },
        paramsJson,
      })
      if (isStandaloneMode() && activeRunId.current === id) reserve(id, values)
    } catch (failure) {
      if (isStandaloneMode()) {
        if (activeRunId.current === id) {
          activeRunId.current = null
          setInputError(toError(failure).message)
        }
        return
      }
      setFailure({ runId: id, message: `${toError(failure).message} · ${t('durable.ambiguous')}` })
    } finally {
      admission.current = false
      setPendingRunId(null)
    }
  }
  const backToRuns = () => {
    activeRunId.current = null
    back()
    setInputError(null)
  }
  return { busy, isCurrentPending, error, start, backToRuns }
}

function runSubtitle(
  capabilities: ExecutionCapabilities | null,
  detail: boolean,
  text: ReturnType<typeof useDemoText>
) {
  if (isStandaloneMode())
    return detail
      ? undefined
      : text(
          '查看跨日任务，处理等待、定时与外部回执。',
          'Track long-running tasks, callbacks, timers and external receipts.'
        )
  return capabilities ? `${capabilities.target} · ${capabilities.environment}` : undefined
}

export default function DurableRuns() {
  const { t } = useTranslation()
  const { capabilities, error: capabilityError, refresh } = useExecutionCapabilities()
  const route = useDurableRunRoute()
  const { runId, code, version, setCode } = route
  const text = useDemoText()
  usePageTitle('durable.title')
  useRunNavigationScroll(runId)
  const { items, cursor, status, setStatus, pending, loaded, listError, load } = useDurableRunList(
    code,
    capabilities?.target === 'DURABLE' && !runId
  )
  const { busy, isCurrentPending, error, start, backToRuns } = useRunAdmission(route, capabilities)
  const runs = (
    <RunList
      code={code}
      version={version}
      status={status}
      setCode={setCode}
      setStatus={setStatus}
      items={items}
      cursor={cursor}
      load={load}
      pending={pending}
      loaded={loaded}
      error={listError}
    />
  )
  const startForm = (
    <StartForm
      key={JSON.stringify([code, version])}
      code={code || (isStandaloneMode() ? 'agent-research-tbbpm' : '')}
      version={version}
      busy={busy}
      enabled={capabilities?.admissionEnabled === true && !busy}
      onStart={start}
    />
  )
  return (
    <DataPageShell
      title={t('durable.title')}
      accent="operate"
      eyebrow={t('nav.operate')}
      subtitle={runSubtitle(capabilities, !!runId, text)}
      actions={
        runId ? (
          <Button onClick={backToRuns} disabled={isCurrentPending}>
            {t('durable.backToRuns')}
          </Button>
        ) : undefined
      }
    >
      <ExecutionAvailability
        capabilities={capabilities}
        error={capabilityError}
        refresh={refresh}
        processPath={createOperateExecutionPath({ processCode: code, version })}
      />
      {capabilities?.target === 'DURABLE' && error && <Alert type="error" title={error} />}
      {capabilities?.target === 'DURABLE' &&
        (runId ? (
          <RunSelection runId={runId} capabilities={capabilities} busy={isCurrentPending} />
        ) : (
          <RunTabs
            runs={runs}
            startForm={startForm}
            operatorEnabled={capabilities.operatorEnabled}
          />
        ))}
    </DataPageShell>
  )
}

function RunTabs({
  runs,
  startForm,
  operatorEnabled,
}: {
  runs: ReactNode
  startForm: ReactNode
  operatorEnabled: boolean
}) {
  const { t } = useTranslation()
  const text = useDemoText()
  const demo = isStandaloneMode()
  return (
    <Tabs
      className={demo ? styles.tabs : undefined}
      items={[
        {
          key: 'runs',
          label: demo ? t('studio.recentRuns') : t('durable.title'),
          children: (
            <Space orientation="vertical" size={demo ? 16 : undefined} style={{ width: '100%' }}>
              {runs}
              {!demo && startForm}
            </Space>
          ),
        },
        ...(demo
          ? [{ key: 'create', label: text('创建运行', 'Start run'), children: startForm }]
          : []),
        {
          key: 'outbox',
          label: demo ? text('事件投递', 'Outbox') : 'Outbox',
          children: <DurableOutboxPanel operatorEnabled={operatorEnabled} />,
        },
      ]}
    />
  )
}

function RunSelection({
  runId,
  capabilities,
  busy,
}: {
  runId: string
  capabilities: ExecutionCapabilities
  busy: boolean
}) {
  const { t } = useTranslation()
  const navigate = useNavigate()
  if (busy) return <Alert type="info" title={t('durable.reserved')} description={runId} />
  return (
    <DurableRunDetails
      key={runId}
      runId={runId}
      capabilities={capabilities}
      onOpenProcess={(code) => void navigate(createOperateProcessPath(code))}
    />
  )
}

function RunRecords({
  code,
  version,
  items,
  pending,
  loaded,
  error,
}: {
  code: string
  version: string
  items: DurableRun[]
  pending: boolean
  loaded: boolean
  error: string | null
}) {
  const { t } = useTranslation()
  const desktop = isStandaloneMode() ? ['lg' as const] : undefined
  const compact = useMediaQuery('(max-width: 767px)')
  const emptyText = t(
    pending ? 'durable.loadingList' : error ? 'durable.listUnavailable' : 'durable.noResults'
  )
  return compact && !isStandaloneMode() ? (
    <DurableRecordList
      label={t('durable.title')}
      loading={pending}
      emptyText={emptyText}
      records={items.map((row) => ({
        key: row.runId,
        title: (
          <Link to={createDurableRunPath({ runId: row.runId, code, version })}>
            {row.processCode}
          </Link>
        ),
        status: <Tag>{t(`studio.runStatus.${row.status}`)}</Tag>,
        fields: [
          {
            key: 'run',
            label: t('durable.run'),
            value: <Typography.Text copyable>{row.runId}</Typography.Text>,
          },
          {
            key: 'version',
            label: t('durable.version'),
            value: row.version ?? t('durable.inline'),
          },
          { key: 'control', label: t('durable.control'), value: row.control.state },
          { key: 'created', label: t('durable.created'), value: row.createdAt },
        ],
      }))}
    />
  ) : (
    <Table<DurableRun>
      loading={{
        spinning: pending,
        description: t(loaded ? 'durable.refreshingList' : 'durable.loadingList'),
      }}
      locale={{ emptyText }}
      scroll={isStandaloneMode() ? undefined : { x: 'max-content' }}
      className={isStandaloneMode() ? styles.records : undefined}
      rowKey="runId"
      dataSource={items}
      pagination={false}
      columns={[
        {
          title: isStandaloneMode() ? t('studio.recentRun') : t('durable.run'),
          render: (_, row) => (
            <Link to={createDurableRunPath({ runId: row.runId, code, version })}>
              {isStandaloneMode() ? <DemoRunLink run={row} /> : row.runId}
            </Link>
          ),
        },
        { title: t('durable.code'), responsive: desktop, dataIndex: 'processCode' },
        { title: t('durable.version'), responsive: desktop, dataIndex: 'version' },
        {
          title: t('durable.status'),
          width: isStandaloneMode() ? 106 : undefined,
          render: (_, row) =>
            isStandaloneMode() ? <DemoStatus run={row} /> : <Tag>{row.status}</Tag>,
        },
        {
          title: t('durable.control'),
          responsive: desktop,
          render: (_, row) => (isStandaloneMode() ? <DemoControl run={row} /> : row.control.state),
        },
        {
          title: t('durable.created'),
          responsive: desktop,
          dataIndex: 'createdAt',
          render: isStandaloneMode() ? formatDateTime : undefined,
        },
      ]}
    />
  )
}

function RunList({
  code,
  version,
  status,
  setCode,
  setStatus,
  items,
  cursor,
  load,
  pending,
  loaded,
  error,
}: {
  pending: boolean
  loaded: boolean
  error: string | null
  code: string
  version: string
  status: string | undefined
  setCode: (value: string) => void
  setStatus: (value: string | undefined) => void
  items: DurableRun[]
  cursor: string | null
  load: (cursor?: string) => Promise<void>
}) {
  const { t } = useTranslation()
  return (
    <>
      {error && <Alert type="error" title={error} />}
      {!isStandaloneMode() && (
        <Alert type="info" title={t('durable.authority')} description={t('durable.retention')} />
      )}
      <Space wrap className={isStandaloneMode() ? styles.filters : undefined}>
        <Input
          aria-label={t('durable.code')}
          placeholder={t('durable.code')}
          value={code}
          onChange={(event) => setCode(event.target.value)}
        />
        <Select
          aria-label={t('durable.status')}
          placeholder={t('durable.status')}
          allowClear
          value={status}
          onChange={setStatus}
          style={{ minWidth: 160 }}
          options={['RUNNABLE', 'RUNNING', 'WAITING', 'SUCCEEDED', 'FAILED', 'CANCELLED'].map(
            (value) => ({
              value,
              label: isStandaloneMode() ? t(`studio.runStatus.${value}`) : value,
            })
          )}
        />
        <Button loading={pending} onClick={() => void load()}>
          {t('durable.refresh')}
        </Button>
      </Space>
      {pending && (
        <span role="status">{t(loaded ? 'durable.refreshingList' : 'durable.loadingList')}</span>
      )}
      <RunRecords
        code={code}
        version={version}
        items={items}
        pending={pending}
        loaded={loaded}
        error={error}
      />
      {cursor && (
        <Button disabled={pending} onClick={() => void load(cursor)}>
          {t('durable.more')}
        </Button>
      )}
    </>
  )
}

function ExecutionAvailability({
  capabilities,
  error,
  refresh,
  processPath,
}: {
  capabilities: ExecutionCapabilities | null
  error: Error | null
  refresh: () => Promise<void>
  processPath: string
}) {
  const { t } = useTranslation()
  if (error)
    return (
      <Alert
        type="error"
        title={error.message}
        action={<Button onClick={() => void refresh()}>{t('durable.refresh')}</Button>}
      />
    )
  if (!capabilities) return <Alert type="info" title={t('durable.loadingCapabilities')} />
  return capabilities.target === 'PROCESS' ? (
    <Alert
      type="info"
      title={t('durable.unavailable')}
      action={<Link to={processPath}>{t('executions.title')}</Link>}
    />
  ) : null
}
