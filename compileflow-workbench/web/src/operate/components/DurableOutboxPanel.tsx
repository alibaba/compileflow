import { Alert, Button, Form, Input, Modal, Select, Space, Table, Typography } from 'antd'
import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import {
  listDurableOutboxEvents,
  resolveDurableOutbox,
  type DurableOutbox,
} from '@/shared/api/durable'
import { toError } from '@/shared/errors'
import { ROUTES } from '@/shared/navigation/routes'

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
        rowKey="eventId"
        pagination={false}
        columns={[
          {
            title: t('durable.run'),
            render: (_, row) => (
              <Link to={`${ROUTES.OPERATE_DURABLE_RUNS}?runId=${encodeURIComponent(row.runId)}`}>
                {row.runId}
              </Link>
            ),
          },
          { title: t('durable.event'), dataIndex: 'eventType' },
          { title: t('durable.status'), dataIndex: 'status' },
          { title: t('durable.attempts'), dataIndex: 'attemptCount' },
          {
            title: t('durable.actions'),
            render: (_, row) =>
              operatorEnabled &&
              ['PENDING', 'ABANDONED'].includes(row.status) && (
                <Button onClick={() => setSelected(row)}>{t('durable.resolve')}</Button>
              ),
          },
        ]}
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
          <Form.Item name="decision" label={t('durable.decision')} rules={[{ required: true }]}>
            <Select options={['RETRY', 'ABANDON'].map((value) => ({ value, label: value }))} />
          </Form.Item>
          <Form.Item
            name="reason"
            label={t('durable.reason')}
            rules={[{ required: true, whitespace: true }]}
          >
            <Input.TextArea />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  )
}
