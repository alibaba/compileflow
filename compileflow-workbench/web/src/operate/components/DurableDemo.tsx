import { ArrowRightOutlined, CheckOutlined, FastForwardOutlined } from '@ant-design/icons'
import { Alert, Button, Form, Select, Space, Tag, Typography } from 'antd'
import { useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import type {
  DurableDefinition,
  DurableOutbox,
  DurableRun,
  DurableWork,
} from '@/shared/api/durable'
import { toError } from '@/shared/errors'
import { formatDateTime } from '@/shared/i18n/dateTime'
import { FlowDiagram, usePreviewGraph } from '@/shared/processes/presentation/FlowPreview'
import preview from '@/shared/processes/presentation/FlowPreview.module.css'

import styles from './DurableDemo.module.css'
import type { useDurableRunData } from './useDurableRunData'

type Catalog = ReturnType<typeof import('@/shared/api/durableDemo').catalog>

export function useDemoText() {
  const { i18n } = useTranslation()
  return (zh: string, en: string) => (i18n?.language?.startsWith('zh') ? zh : en)
}

export function DemoRouteFields() {
  const { t } = useTranslation()
  const form = Form.useFormInstance()
  const [catalog, setCatalog] = useState<Catalog>([])
  const [error, setError] = useState<string>()
  const code = Form.useWatch<string>('processCode', form)
  const selector = Form.useWatch<string>('selector', form)
  const selected = catalog.find((item) => item.code === code)
  const choices = selector === 'alias' ? selected?.aliases : selected?.versions
  useEffect(() => {
    let live = true
    void import('@/shared/api/durableDemo')
      .then(({ catalog }) => {
        if (!live) return
        const items = catalog()
        setCatalog(items)
        const initial =
          items.find((item) => item.code === form.getFieldValue('processCode')) ?? items[0]
        if (initial && !form.getFieldValue('target'))
          form.setFieldsValue({ processCode: initial.code, target: initial.versions[0] })
      })
      .catch((failure) => {
        if (live) setError(toError(failure).message)
      })
    return () => {
      live = false
    }
  }, [form])
  return (
    <>
      {error && <Alert type="error" title={error} />}
      <div className={styles.route}>
        <Form.Item name="processCode" label={t('durable.code')} rules={[{ required: true }]}>
          <Select
            showSearch
            loading={!catalog.length && !error}
            options={catalog.map((item) => ({ value: item.code, label: item.code }))}
            onChange={(value: string) =>
              form.setFieldsValue({
                selector: 'version',
                target: catalog.find((item) => item.code === value)?.versions[0],
              })
            }
          />
        </Form.Item>
        <Form.Item name="selector" label={t('durable.selector')}>
          <Select
            options={[
              { value: 'version', label: t('durable.version') },
              { value: 'alias', label: 'Alias', disabled: !selected?.aliases.length },
            ]}
            onChange={(value: string) =>
              form.setFieldValue(
                'target',
                value === 'alias' ? selected?.aliases[0] : selected?.versions[0]
              )
            }
          />
        </Form.Item>
        <Form.Item name="target" label={t('durable.target')} rules={[{ required: true }]}>
          <Select options={choices?.map((value) => ({ value, label: value }))} />
        </Form.Item>
      </div>
    </>
  )
}

function useRunName(run: DurableRun) {
  const text = useDemoText()
  const labels: Record<string, string> = {
    'agent-research-tbbpm': text('AI Agent · 跨日研究简报', 'AI Agent · Multi-day research brief'),
    'payment-process-tbbpm': text('支付回执核实', 'Payment reconciliation'),
    'order-approval-bpmn': text('订单审批', 'Order approval'),
    'refund-workflow-tbbpm': text('延期退款', 'Scheduled refund'),
  }
  return labels[run.processCode] ?? run.processCode
}

export function DemoStatus({ run }: { run: DurableRun }) {
  const { t } = useTranslation()
  const text = useDemoText()
  const color = {
    WAITING: 'gold',
    SUCCEEDED: 'green',
    FAILED: 'red',
    CANCELLED: 'default',
    RUNNABLE: 'blue',
    RUNNING: 'blue',
  }[run.status]
  if (!run.completedAt && run.control.state === 'PAUSED')
    return <Tag color="orange">{text('已暂停', 'Paused')}</Tag>
  return <Tag color={color}>{t(`studio.runStatus.${run.status}`)}</Tag>
}

export function DemoControl({ run }: { run: DurableRun }) {
  const text = useDemoText()
  if (run.completedAt) return <>—</>
  if (run.control.state === 'PAUSED') return <>{text('已暂停', 'Paused')}</>
  if (run.termination) return <>{text('等待确认', 'Draining')}</>
  return <>{text('正常', 'Active')}</>
}

export function DemoRunHeader({ run }: { run: DurableRun }) {
  const title = useRunName(run)
  return (
    <div className={styles.identity}>
      <div>
        <h2>{title}</h2>
        <DemoStatus run={run} />
      </div>
      <Typography.Text type="secondary" copyable={{ text: run.runId }}>
        {run.runId}
      </Typography.Text>
    </div>
  )
}

export function DemoRunLink({ run }: { run: DurableRun }) {
  const name = useRunName(run)
  return (
    <span className={styles.link}>
      <strong>
        {name} <ArrowRightOutlined />
      </strong>
      <small title={run.runId}>{run.runId}</small>
      <span className={styles.compact}>
        {run.processCode} · {run.version}
        <br />
        {formatDateTime(run.createdAt)}
      </span>
    </span>
  )
}

export function DemoDeliveryStatus({ status }: { status: string }) {
  const text = useDemoText()
  const labels: Record<string, string> = {
    DELIVERED: text('已送达', 'Delivered'),
    PENDING: text('待投递', 'Pending'),
    ABANDONED: text('已放弃', 'Abandoned'),
  }
  return <span title={status}>{labels[status] ?? status}</span>
}

export function DemoDecision({ decision }: { decision: string }) {
  const text = useDemoText()
  const labels: Record<string, string> = {
    CONFIRM_SUCCEEDED: text('已成功，录入回执', 'Confirmed successful'),
    CONFIRM_NOT_EXECUTED_RETRY: text('未执行，重新发起', 'Not executed, retry'),
    FAIL_RUN: text('确认失败，终止运行', 'Fail the run'),
    RETRY: text('重新投递', 'Retry delivery'),
    ABANDON: text('放弃投递', 'Abandon delivery'),
  }
  return <span title={decision}>{labels[decision] ?? decision}</span>
}

export function DemoDelivery({ item }: { item: DurableOutbox }) {
  const { t } = useTranslation()
  return (
    <span className={styles.link}>
      <strong>{item.processCode}</strong>
      <small title={item.runId}>{item.runId}</small>
      <span className={styles.compact}>
        <DemoEvent code={item.eventType} />
        <DemoDeliveryStatus status={item.status} /> · {t('durable.attempts')} {item.attemptCount}
      </span>
    </span>
  )
}

function RunDiagram({ definition, active }: { definition: DurableDefinition; active?: string }) {
  const text = useDemoText()
  const { graph } = usePreviewGraph(definition.xml, definition.modelType)
  const [selected, setSelected] = useState<string>()
  const viewport = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const area = viewport.current
    const target = area?.querySelector('[data-active="true"]')
    if (!area || !target) return
    const center = () => {
      const box = target.getBoundingClientRect()
      area.scrollLeft +=
        box.left + box.width / 2 - area.getBoundingClientRect().left - area.clientWidth / 2
    }
    center()
    if (typeof ResizeObserver === 'undefined') return
    const resize = new ResizeObserver(center)
    resize.observe(area)
    return () => resize.disconnect()
  }, [graph, active])
  if (!graph?.nodes.length) return null
  const node = graph.nodes.find((item) => item.id === (selected ?? active))
  return (
    <>
      <div ref={viewport} className={styles.diagram}>
        <div className={preview.preview}>
          <FlowDiagram
            graph={graph}
            activeCounts={active ? new Map([[active, 1]]) : undefined}
            selectedNodeId={node?.id}
            onSelectNode={setSelected}
            diagramLabel={text('运行流程图', 'Run diagram')}
          />
        </div>
      </div>
      {node && (
        <div role="status" className={styles.node}>
          <strong>{node.name || node.id}</strong>
          <code>{node.id}</code>
          <span>
            {text('入边', 'Incoming')}{' '}
            {graph.edges.filter((edge) => edge.targetId === node.id).length}
          </span>
          <span>
            {text('出边', 'Outgoing')}{' '}
            {graph.edges.filter((edge) => edge.sourceId === node.id).length}
          </span>
          {node.id === active && <Tag color="gold">{text('当前停留', 'Active')}</Tag>}
        </div>
      )}
    </>
  )
}

function describe(
  work: DurableWork | undefined,
  code: string,
  text: ReturnType<typeof useDemoText>
) {
  if (work?.timer && code !== 'refund-workflow-tbbpm')
    return text('正在等待定时器触发。', 'Waiting for the scheduled time.')
  if (work?.timer)
    return text(
      '退款已排期，模拟到期后查看处理结果。',
      'The refund is scheduled. Simulate the timer firing to see the outcome.'
    )
  if (work?.effect)
    return text(
      '支付渠道没有返回确定的扣款结果，请先核实回执。',
      'The payment provider returned no receipt. Review the charge before continuing.'
    )
  if (code === 'agent-research-tbbpm' && work?.waitOccurrence)
    return text(
      'AI Agent 已汇总 12 份资料，正在等候简报审核。',
      'The AI agent has summarized 12 sources. The brief awaits review.'
    )
  return work?.waitOccurrence
    ? text('正在等待业务系统回调。', 'Waiting for a business callback.')
    : undefined
}

interface DemoRunProps {
  detail: ReturnType<typeof useDurableRunData>
  enabled: boolean
  review: (effect: DurableWork['effect']) => void
}

function AdvanceButton({ detail, work }: { detail: DemoRunProps['detail']; work: DurableWork }) {
  const text = useDemoText()
  const { run, loading, load, readResult, setError } = detail
  const [busy, setBusy] = useState(false)
  const pending = work.waitOccurrence ?? work.timer
  if (!pending || !run) return null
  const advance = async () => {
    if (busy) return
    setBusy(true)
    try {
      const demo = await import('@/shared/api/durableDemo')
      demo.advance(run.runId, String(pending.frontierId), run.control.revision)
      await load()
      await readResult()
    } catch (failure) {
      setError(toError(failure).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <Button
      type="primary"
      loading={busy}
      disabled={loading || run.control.state !== 'ACTIVE'}
      onClick={() => void advance()}
      icon={work.timer ? <FastForwardOutlined /> : <CheckOutlined />}
    >
      {work.timer
        ? text('模拟计时到期', 'Simulate timer')
        : text('模拟回调，完成等待', 'Simulate callback')}
    </Button>
  )
}

function RunIntervention({
  detail,
  review,
  enabled,
  current,
}: DemoRunProps & { current: DurableWork }) {
  const text = useDemoText()
  const hint = describe(current, detail.run!.processCode, text)
  const note =
    current.waitOccurrence?.event ??
    (typeof current.timer?.dueAt === 'string'
      ? formatDateTime(current.timer.dueAt)
      : current.effect?.reviewReason)
  return (
    <div className={styles.intro}>
      <Space orientation="vertical" size={2}>
        <strong>{hint}</strong>
        {note != null && <Typography.Text type="secondary">{String(note)}</Typography.Text>}
      </Space>
      {enabled &&
        (current.effect ? (
          <Button type="primary" disabled={detail.loading} onClick={() => review(current.effect)}>
            {text('核实支付回执', 'Review receipt')}
          </Button>
        ) : (
          <AdvanceButton detail={detail} work={current} />
        ))}
    </div>
  )
}

export function DemoRunPanel(props: DemoRunProps) {
  const { run, definition, work } = props.detail
  const text = useDemoText()
  if (!run) return null
  const current = work?.items[0]
  const active = (current?.waitOccurrence ?? current?.timer ?? current?.effect)?.elementId
  return (
    <section className={styles.panel} aria-label={text('模拟运行', 'Simulated run')}>
      {current && <RunIntervention {...props} current={current} />}
      {definition && (
        <RunDiagram
          definition={definition}
          active={typeof active === 'string' ? active : undefined}
        />
      )}
    </section>
  )
}

const eventNames: Record<string, [string, string]> = {
  RUN_CREATED: ['创建运行', 'Run created'],
  RUN_SUCCEEDED: ['运行完成', 'Run completed'],
  RUN_FAILED: ['运行失败', 'Run failed'],
  RUN_CANCELLED: ['已取消', 'Cancelled'],
  RUN_CANCEL_REQUESTED: ['请求取消', 'Cancellation requested'],
  RUN_FAILURE_REQUESTED: ['请求终止', 'Failure requested'],
  RUN_PAUSE_REQUESTED: ['请求暂停', 'Pause requested'],
  RUN_PAUSED: ['已暂停', 'Paused'],
  RUN_RESUMED: ['已恢复', 'Resumed'],
  WAIT_COMMITTED: ['等待回调', 'Waiting for callback'],
  WAIT_COMPLETED: ['收到回调', 'Callback received'],
  TIMER_COMMITTED: ['设置定时器', 'Timer scheduled'],
  TIMER_FIRED: ['定时器触发', 'Timer fired'],
  EFFECT_COMMITTED: ['发起外部任务', 'External task dispatched'],
  EFFECT_RESULT_RECORDED: ['已记录外部结果', 'External result recorded'],
  EFFECT_COMPLETED: ['外部任务完成', 'External task completed'],
  EFFECT_OUTCOME_UNKNOWN: ['外部结果不确定', 'External outcome unknown'],
  EFFECT_REVIEW_REQUIRED: ['等待人工核实', 'Review required'],
  EFFECT_RESOLVED_CONFIRM_SUCCEEDED: ['已核实成功', 'Success confirmed'],
  EFFECT_RESOLVED_CONFIRM_NOT_EXECUTED_RETRY: ['已确认未执行', 'No execution confirmed'],
  EFFECT_REDISPATCH_SCHEDULED: ['重新调度', 'Retry scheduled'],
  EFFECT_RESOLVED_FAIL_RUN: ['核实后终止', 'Stopped after review'],
  OUTBOX_RESOLVED_PENDING: ['重新投递', 'Delivery retried'],
  OUTBOX_RESOLVED_ABANDONED: ['放弃投递', 'Delivery abandoned'],
}

export function DemoEvent({ code }: { code: string }) {
  const text = useDemoText()
  const names = eventNames[code]
  return (
    <span className={styles.link}>
      {names && <strong>{text(...names)}</strong>}
      <small>{code}</small>
    </span>
  )
}
