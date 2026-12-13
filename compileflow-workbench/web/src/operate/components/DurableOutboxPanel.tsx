import { Alert, Button, Form, Input, Modal, Select, Space, Table, Typography } from 'antd'
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import {
  listDurableOutboxEvents,
  resolveDurableOutbox,
  type DurableOutbox,
} from '@/shared/api/durable'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { toError } from '@/shared/errors'
import { ROUTES } from '@/shared/navigation/routes'

import { DemoEvent, DemoDelivery, DemoDeliveryStatus, DemoDecision } from './DurableDemo'
import styles from './DurableDemo.module.css'

export function DurableOutboxPanel({ operatorEnabled }: { operatorEnabled: boolean }) {
  const { t } = useTranslation()
  const [items, setItems] = useState<DurableOutbox[]>([])
  const [cursor, setCursor] = useState<string | null>(null)
  const [selected, setSelected] = useState<DurableOutbox | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [pending, setPending] = useState(true)
  const [loaded, setLoaded] = useState(false)
  const [listError, setListError] = useState<string | null>(null)
  const [form] = Form.useForm<{ decision: string; reason: string }>()
  const generation = useRef(0)
  const mutation = useRef(false)
  const formIdentity = useRef<string | null>(null)
  const selectionIdentity = selected
    ? JSON.stringify([selected.runId, selected.eventId, selected.revision])
    : null
  useLayoutEffect(() => {
    if (formIdentity.current === selectionIdentity) return
    formIdentity.current = selectionIdentity
    if (selectionIdentity !== null) {
      form.resetFields()
      setError(null)
    }
  }, [form, selectionIdentity])
  const load = useCallback(async (next?: string) => {
    const current = ++generation.current
    setPending(true)
    setListError(null)
    try {
      const page = await listDurableOutboxEvents(undefined, next)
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
  }, [])
  useEffect(() => {
    void load()
    return () => {
      generation.current += 1
    }
  }, [load])
  const resolve = async () => {
    if (!selected || mutation.current) return
    mutation.current = true
    setBusy(true)
    setError(null)
    try {
      const values = await form.validateFields()
      await resolveDurableOutbox(selected.runId, selected.eventId, {
        expectedRevision: selected.revision,
        ...values,
      })
      setSelected(null)
      form.resetFields()
      await load()
    } catch (failure) {
      setError(toError(failure).message)
    } finally {
      mutation.current = false
      setBusy(false)
    }
  }
  return (
    <Space orientation="vertical" style={{ width: '100%' }}>
      <Typography.Paragraph>{t('durable.outboxExplanation')}</Typography.Paragraph>
      {listError && <Alert type="error" title={listError} />}
      {error && <Alert type="error" title={error} />}
      <Button loading={pending} onClick={() => void load()}>
        {t('durable.refresh')}
      </Button>
      {pending && (
        <span role="status">{t(loaded ? 'durable.refreshingList' : 'durable.loadingList')}</span>
      )}
      <OutboxRecords
        items={items}
        pending={pending}
        loaded={loaded}
        listError={listError}
        operatorEnabled={operatorEnabled}
        setSelected={setSelected}
      />
      {cursor && (
        <Button disabled={pending} onClick={() => void load(cursor)}>
          {t('durable.more')}
        </Button>
      )}
      <Modal
        open={!!selected}
        title={t('durable.resolve')}
        confirmLoading={busy}
        onCancel={() => {
          if (!busy) setSelected(null)
        }}
        onOk={() => void resolve()}
      >
        <Form form={form} layout="vertical">
          <OutboxDecision selected={selected} />
        </Form>
      </Modal>
    </Space>
  )
}

function OutboxDecision({ selected }: { selected: DurableOutbox | null }) {
  const { t } = useTranslation()
  return (
    <>
      <Form.Item name="decision" label={t('durable.decision')} rules={[{ required: true }]}>
        <Select
          options={['RETRY', 'ABANDON'].map((value) => ({
            value,
            label: isStandaloneMode() ? <DemoDecision decision={value} /> : value,
            disabled: isStandaloneMode() && selected?.status === 'ABANDONED' && value === 'ABANDON',
          }))}
        />
      </Form.Item>
      <Form.Item
        name="reason"
        label={t('durable.reason')}
        rules={[{ required: true, whitespace: true }]}
      >
        <Input.TextArea />
      </Form.Item>
    </>
  )
}

function OutboxRecords({
  items,
  pending,
  loaded,
  listError,
  operatorEnabled,
  setSelected,
}: {
  items: DurableOutbox[]
  pending: boolean
  loaded: boolean
  listError: string | null
  operatorEnabled: boolean
  setSelected: (row: DurableOutbox) => void
}) {
  const { t } = useTranslation()
  return (
    <Table<DurableOutbox>
      loading={{
        spinning: pending,
        description: t(loaded ? 'durable.refreshingList' : 'durable.loadingList'),
      }}
      locale={{
        emptyText: t(
          pending
            ? 'durable.loadingList'
            : listError
              ? 'durable.listUnavailable'
              : 'durable.noResults'
        ),
      }}
      dataSource={items}
      className={isStandaloneMode() ? styles.records : undefined}
      rowKey="eventId"
      pagination={false}
      columns={[
        {
          title: t('durable.run'),
          render: (_, row) => (
            <Link to={`${ROUTES.OPERATE_DURABLE_RUNS}?runId=${encodeURIComponent(row.runId)}`}>
              {isStandaloneMode() ? <DemoDelivery item={row} /> : row.runId}
            </Link>
          ),
        },
        {
          title: t('durable.event'),
          dataIndex: 'eventType',
          responsive: isStandaloneMode() ? ['lg'] : undefined,
          render: isStandaloneMode() ? (code: string) => <DemoEvent code={code} /> : undefined,
        },
        {
          title: t('durable.status'),
          responsive: isStandaloneMode() ? ['lg'] : undefined,
          dataIndex: 'status',
          render: isStandaloneMode()
            ? (status: string) => <DemoDeliveryStatus status={status} />
            : undefined,
        },
        {
          title: t('durable.attempts'),
          responsive: isStandaloneMode() ? ['lg'] : undefined,
          dataIndex: 'attemptCount',
        },
        {
          title: t('durable.actions'),
          width: isStandaloneMode() ? 120 : undefined,
          render: (_, row) =>
            operatorEnabled &&
            ['PENDING', 'ABANDONED'].includes(row.status) && (
              <Button onClick={() => setSelected(row)}>{t('durable.resolve')}</Button>
            ),
        },
      ]}
    />
  )
}
