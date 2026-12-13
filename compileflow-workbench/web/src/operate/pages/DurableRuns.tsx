import { Alert, Button, Form, Input, Select, Space, Table, Tabs, Tag, Typography } from 'antd'
import { type ReactNode, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useSearchParams } from 'react-router-dom'

import {
  DemoRouteFields,
  DemoRunLink,
  DemoControl,
  DemoStatus,
  useDemoText,
} from '@/operate/components/DurableDemo'
import styles from '@/operate/components/DurableDemo.module.css'
import { DurableOutboxPanel } from '@/operate/components/DurableOutboxPanel'
import { DurableRunDetails } from '@/operate/components/DurableRunDetails'
import { listDurableRuns, startDurableRun, type DurableRun } from '@/shared/api/durable'
import type { ExecutionCapabilities } from '@/shared/api/execution'
import { requireObjectJson } from '@/shared/api/executionJson'
import { DataPageShell } from '@/shared/components/page'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { toError } from '@/shared/errors'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { formatDateTime } from '@/shared/i18n/dateTime'
import { createRandomUuid } from '@/shared/identifiers'
import { ROUTES } from '@/shared/navigation/routes'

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
          <DemoRouteFields />
        ) : (
          <>
            <Form.Item
              name="processCode"
              label={t('durable.code')}
              rules={[{ required: true, whitespace: true }]}
            >
              <Input />
            </Form.Item>
            <Space align="start">
              <Form.Item name="selector" label={t('durable.selector')}>
                <Select
                  options={[
                    { value: 'version', label: t('durable.version') },
                    { value: 'alias', label: 'Alias' },
                  ]}
                  style={{ width: 160 }}
                />
              </Form.Item>
              <Form.Item
                name="target"
                label={t('durable.target')}
                rules={[{ required: true, whitespace: true }]}
              >
                <Input />
              </Form.Item>
            </Space>
          </>
        )}
        <Form.Item name="params" label={t('durable.params')}>
          <Input.TextArea rows={4} />
        </Form.Item>
        <Button type="primary" htmlType="submit" loading={busy} disabled={!enabled}>
          {t('durable.start')}
        </Button>
      </Form>
    </>
  )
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

export default function DurableRuns() {
  const { t } = useTranslation()
  const text = useDemoText()
  usePageTitle('durable.title')
  const { capabilities, error: capabilityError, refresh } = useExecutionCapabilities()
  const [search, setSearch] = useSearchParams()
  const runId = search.get('runId')
  useRunNavigationScroll(runId)
  const [items, setItems] = useState<DurableRun[]>([])
  const [cursor, setCursor] = useState<string | null>(null)
  const [code, setCode] = useState(search.get('code') ?? '')
  const [status, setStatus] = useState<string>()
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [pending, setPending] = useState(true)
  const [loaded, setLoaded] = useState(false)
  const [listError, setListError] = useState<string | null>(null)
  const generation = useRef(0)
  const admission = useRef(false)
  const load = useCallback(
    async (next?: string) => {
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
    [code, status]
  )
  useEffect(() => {
    setItems([])
    setCursor(null)
    setLoaded(false)
    setListError(null)
    if (capabilities?.target === 'DURABLE' && !runId) void load()
    return () => {
      generation.current += 1
    }
  }, [capabilities?.target, load, runId])
  const start = async (values: StartValues) => {
    if (admission.current) return
    let paramsJson: string
    try {
      paramsJson = requireObjectJson(values.params || '{}', t('durable.objectParams'))
    } catch (failure) {
      setError(toError(failure).message)
      return
    }
    const id = createRandomUuid()
    admission.current = true
    setBusy(true)
    setError(null)
    // The URL retains the identity before the network request; refresh cannot accidentally create a second Run.
    if (!isStandaloneMode()) setSearch({ runId: id })
    try {
      await startDurableRun({
        runId: id,
        processCode: values.processCode,
        routing: { [values.selector]: values.target },
        paramsJson,
      })
      if (isStandaloneMode()) setSearch({ runId: id })
    } catch (failure) {
      const message = toError(failure).message
      setError(isStandaloneMode() ? message : `${message} · ${t('durable.ambiguous')}`)
    } finally {
      admission.current = false
      setBusy(false)
    }
  }
  const runs = (
    <RunList
      code={code}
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
      code={search.get('code') ?? (isStandaloneMode() ? 'agent-research-tbbpm' : '')}
      version={search.get('version') ?? ''}
      busy={busy}
      enabled={capabilities?.admissionEnabled === true}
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
          <Button
            onClick={() => {
              setSearch({})
              setError(null)
            }}
            disabled={busy}
          >
            {t('durable.backToRuns')}
          </Button>
        ) : undefined
      }
    >
      <ExecutionAvailability
        capabilities={capabilities}
        error={capabilityError}
        refresh={refresh}
      />
      {error && <Alert type="error" title={error} />}
      {capabilities?.target === 'DURABLE' &&
        (runId ? (
          <RunSelection runId={runId} capabilities={capabilities} busy={busy} />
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
  if (busy) return <Alert type="info" title={t('durable.reserved')} description={runId} />
  return <DurableRunDetails key={runId} runId={runId} capabilities={capabilities} />
}

function RunList({
  code,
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
  status: string | undefined
  setCode: (value: string) => void
  setStatus: (value: string | undefined) => void
  items: DurableRun[]
  cursor: string | null
  load: (cursor?: string) => Promise<void>
}) {
  const { t } = useTranslation()
  const desktop = isStandaloneMode() ? ['lg' as const] : undefined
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
      <Table<DurableRun>
        loading={{
          spinning: pending,
          description: t(loaded ? 'durable.refreshingList' : 'durable.loadingList'),
        }}
        locale={{
          emptyText: t(
            pending
              ? 'durable.loadingList'
              : error
                ? 'durable.listUnavailable'
                : 'durable.noResults'
          ),
        }}
        className={isStandaloneMode() ? styles.records : undefined}
        rowKey="runId"
        dataSource={items}
        pagination={false}
        columns={[
          {
            title: isStandaloneMode() ? t('studio.recentRun') : t('durable.run'),
            render: (_, row) => (
              <Link to={`${ROUTES.OPERATE_DURABLE_RUNS}?runId=${encodeURIComponent(row.runId)}`}>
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
            render: (_, row) =>
              isStandaloneMode() ? <DemoControl run={row} /> : row.control.state,
          },
          {
            title: t('durable.created'),
            responsive: desktop,
            dataIndex: 'createdAt',
            render: isStandaloneMode() ? formatDateTime : undefined,
          },
        ]}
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
}: {
  capabilities: ExecutionCapabilities | null
  error: Error | null
  refresh: () => Promise<void>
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
    <Alert type="info" title={t('durable.unavailable')} />
  ) : null
}
