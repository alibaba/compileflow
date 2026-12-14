import type { FormInstance } from 'antd'
import {
  Alert,
  Button,
  Descriptions,
  Form,
  Input,
  Modal,
  Radio,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd'
import type { TFunction } from 'i18next'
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
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import { ROUTES } from '@/shared/navigation/routes'

import { DemoEvent, DemoDelivery, DemoDeliveryStatus, DemoDecision } from './DurableDemo'
import styles from './DurableDemo.module.css'
import { DurableRecordList } from './DurableRecordList'
import recordStyles from './DurableRecordList.module.css'

function outboxDecisions(event: DurableOutbox | null, t: TFunction) {
  const decisions = event?.eventType === 'WAIT_COMMITTED' ? ['RETRY'] : ['RETRY', 'ABANDON']
  return decisions.map((value) => ({
    value,
    label: isStandaloneMode() ? (
      <DemoDecision decision={value} />
    ) : (
      t(`durable.outboxDecision.${value}`)
    ),
    disabled: isStandaloneMode() && event?.status === 'ABANDONED' && value === 'ABANDON',
  }))
}

function OutboxReviewFields({
  selected,
  error,
  form,
}: {
  selected: DurableOutbox | null
  error: string | null
  form: FormInstance<{ decision: string; reason: string }>
}) {
  const { t } = useTranslation()
  return (
    <Space orientation="vertical" size="middle" style={{ width: '100%' }}>
      {selected && (
        <>
          <Descriptions
            column={1}
            size="small"
            styles={{ content: { overflowWrap: 'anywhere', minWidth: 0 } }}
            items={[
              {
                key: 'run',
                label: t('durable.run'),
                children: (
                  <Typography.Text copyable style={{ overflowWrap: 'anywhere' }}>
                    {selected.runId}
                  </Typography.Text>
                ),
              },
              {
                key: 'eventId',
                label: t('durable.outboxEventId'),
                children: (
                  <Typography.Text copyable style={{ overflowWrap: 'anywhere' }}>
                    {selected.eventId}
                  </Typography.Text>
                ),
              },
              { key: 'event', label: t('durable.event'), children: selected.eventType },
              { key: 'status', label: t('durable.deliveryStatus'), children: selected.status },
              {
                key: 'revision',
                label: t('durable.outboxRevision'),
                children: selected.revision,
              },
            ]}
          />
          <Alert
            type="warning"
            showIcon
            title={t(
              selected.eventType === 'WAIT_COMMITTED'
                ? 'durable.outboxWaitReview'
                : 'durable.outboxDeliveryReview'
            )}
          />
        </>
      )}
      {error && <Alert type="error" showIcon title={error} />}
      <Form form={form} layout="vertical">
        <Form.Item name="decision" label={t('durable.decision')} rules={[{ required: true }]}>
          <Radio.Group orientation="vertical" options={outboxDecisions(selected, t)} />
        </Form.Item>
        <Form.Item
          name="reason"
          label={t('durable.reason')}
          rules={[{ required: true, whitespace: true }]}
        >
          <Input.TextArea />
        </Form.Item>
      </Form>
    </Space>
  )
}

function OutboxRecords({
  items,
  pending,
  loaded,
  listError,
  operatorEnabled,
  onReview,
}: {
  items: DurableOutbox[]
  pending: boolean
  loaded: boolean
  listError: string | null
  operatorEnabled: boolean
  onReview: (event: DurableOutbox) => void
}) {
  const { t } = useTranslation()
  const compact = useMediaQuery('(max-width: 767px)')
  const loadingText = t(loaded ? 'durable.refreshingList' : 'durable.loadingList')
  const emptyText = t(
    pending ? 'durable.loadingList' : listError ? 'durable.listUnavailable' : 'durable.noResults'
  )
  const demo = isStandaloneMode()
  const desktop = demo ? ['lg' as const] : undefined
  const openRun = (row: DurableOutbox) => (
    <Link to={`${ROUTES.OPERATE_DURABLE_RUNS}?runId=${encodeURIComponent(row.runId)}`}>
      {demo ? <DemoDelivery item={row} /> : row.runId}
    </Link>
  )
  const reviewAction = (row: DurableOutbox) =>
    operatorEnabled &&
    ['PENDING', 'ABANDONED'].includes(row.status) &&
    (row.eventType !== 'WAIT_COMMITTED' || row.status === 'PENDING') ? (
      <Button onClick={() => onReview(row)}>{t('durable.resolve')}</Button>
    ) : undefined

  return (
    <>
      {compact && !demo ? (
        <DurableRecordList
          label="Outbox"
          loading={pending}
          emptyText={emptyText}
          records={items.map((row) => ({
            key: row.eventId,
            title: row.eventType,
            status: <Tag>{row.status}</Tag>,
            fields: [
              {
                key: 'event',
                label: t('durable.outboxEventId'),
                value: <Typography.Text copyable>{row.eventId}</Typography.Text>,
              },
              { key: 'run', label: t('durable.run'), value: openRun(row) },
              { key: 'code', label: t('durable.code'), value: row.processCode },
              { key: 'attempts', label: t('durable.attempts'), value: row.attemptCount },
              { key: 'revision', label: t('durable.outboxRevision'), value: row.revision },
            ],
            action: reviewAction(row),
          }))}
        />
      ) : (
        <Table<DurableOutbox>
          loading={{ spinning: pending, description: loadingText }}
          locale={{ emptyText }}
          dataSource={items}
          rowKey="eventId"
          pagination={false}
          className={demo ? styles.records : undefined}
          scroll={demo ? undefined : { x: 'max-content' }}
          columns={[
            {
              title: t('durable.run'),
              render: (_, row) => openRun(row),
            },
            {
              title: t('durable.event'),
              responsive: desktop,
              render: (_, row) =>
                demo ? (
                  <DemoEvent code={row.eventType} />
                ) : (
                  <Space orientation="vertical" size={0}>
                    <Typography.Text>{row.eventType}</Typography.Text>
                    <Typography.Text copyable className={recordStyles.eventIdentity}>
                      {row.eventId}
                    </Typography.Text>
                  </Space>
                ),
            },
            {
              title: t('durable.deliveryStatus'),
              dataIndex: 'status',
              responsive: desktop,
              render: demo ? (status: string) => <DemoDeliveryStatus status={status} /> : undefined,
            },
            { title: t('durable.attempts'), dataIndex: 'attemptCount', responsive: desktop },
            {
              title: t('durable.actions'),
              width: demo ? 120 : undefined,
              render: (_, row) => reviewAction(row),
            },
          ]}
        />
      )}
    </>
  )
}

export function DurableOutboxPanel({ operatorEnabled }: { operatorEnabled: boolean }) {
  const { t } = useTranslation()
  const [items, setItems] = useState<DurableOutbox[]>([])
  const [cursor, setCursor] = useState<string | null>(null)
  const [selected, setSelected] = useState<DurableOutbox | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [pending, setPending] = useState(true)
  const [loaded, setLoaded] = useState(false)
  const loadingText = t(loaded ? 'durable.refreshingList' : 'durable.loadingList')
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
      {error && !selected && <Alert type="error" title={error} />}
      <Button loading={pending} onClick={() => void load()}>
        {t('durable.refresh')}
      </Button>
      {pending && <span role="status">{loadingText}</span>}
      <OutboxRecords
        items={items}
        pending={pending}
        loaded={loaded}
        listError={listError}
        operatorEnabled={operatorEnabled}
        onReview={setSelected}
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
        <OutboxReviewFields selected={selected} error={error} form={form} />
      </Modal>
    </Space>
  )
}
