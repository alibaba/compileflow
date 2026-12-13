import {
  Alert,
  Button,
  Collapse,
  Descriptions,
  Form,
  Input,
  Modal,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd'
import { useTranslation } from 'react-i18next'

import type { DurableDefinition, DurableRun, DurableWork } from '@/shared/api/durable'
import type { ExecutionCapabilities } from '@/shared/api/execution'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { formatDateTime } from '@/shared/i18n/dateTime'

import {
  DemoDecision,
  DemoEvent,
  DemoRunPanel,
  DemoRunHeader,
  DemoStatus,
  DemoControl,
} from './DurableDemo'
import styles from './DurableDemo.module.css'
import { useDurableRunData } from './useDurableRunData'
import { useDurableRunOperations } from './useDurableRunOperations'

function useTerminationItems(run: DurableRun, terminal: boolean) {
  const { t } = useTranslation()
  const { termination } = run
  const policy = termination?.policy.mode
  const sealedPending = termination?.unresolvedAtSeal.length
  return [
    {
      key: 'termination',
      label: t('durable.termination'),
      children: termination?.kind ?? '-',
    },
    ...(termination
      ? [
          {
            key: 'stopPolicy',
            label: t('durable.stopPolicy'),
            children: policy
              ? t(policy === 'BOUNDED_DRAIN' ? 'durable.boundedDrain' : 'durable.waitConfirmed')
              : '-',
          },
          {
            key: 'drainDeadline',
            label: t('durable.drainDeadline'),
            children: termination.drainDeadline ?? '-',
          },
        ]
      : []),
    ...(terminal && sealedPending !== undefined
      ? [
          {
            key: 'sealedPending',
            label: t('durable.unresolvedAtSeal'),
            children: sealedPending,
          },
        ]
      : []),
  ]
}

function RunRetryDiagnostic({ retry }: { retry: NonNullable<DurableRun['retry']> }) {
  const { t } = useTranslation()
  const unavailable = t('durable.retryUnavailable')
  const code = typeof retry.code === 'string' && retry.code.trim() ? retry.code : undefined
  let reason = 'durable.retryUnknown'
  switch (code) {
    case 'TURN_EXECUTION_FAULT':
      reason = 'durable.retryTurnFault'
      break
    case 'CONTINUATION_INVALID':
      reason = 'durable.retryContinuationInvalid'
      break
    case 'OCCURRENCE_RESULT_INVALID':
      reason = 'durable.retryOccurrenceResultInvalid'
      break
    case 'PUBLICATION_SEAL_UNSUPPORTED':
      reason = 'durable.retryPublicationSealUnsupported'
      break
    case 'PUBLICATION_CLOSED':
      reason = 'durable.retryPublicationClosed'
      break
  }
  return (
    <section aria-label={t('durable.retryDiagnostic')}>
      <Descriptions
        title={t('durable.retryDiagnostic')}
        bordered
        column={2}
        size="small"
        items={[
          { key: 'reason', label: t('durable.retryReason'), children: t(reason), span: 2 },
          {
            key: 'code',
            label: t('durable.retryCode'),
            children: code ? <Typography.Text code>{code}</Typography.Text> : unavailable,
          },
          {
            key: 'faults',
            label: t('durable.retryFaults'),
            children:
              typeof retry.consecutiveTurnFaults === 'number' &&
              Number.isSafeInteger(retry.consecutiveTurnFaults) &&
              retry.consecutiveTurnFaults > 0
                ? retry.consecutiveTurnFaults
                : unavailable,
          },
          {
            key: 'observedAt',
            label: t('durable.retryObservedAt'),
            children:
              typeof retry.observedAt === 'string' && retry.observedAt.trim()
                ? retry.observedAt
                : unavailable,
            span: 2,
          },
        ]}
      />
    </section>
  )
}

function RunSummary({ run }: { run: DurableRun }) {
  const { t } = useTranslation()
  const terminal = ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(run.status)
  const terminationItems = useTerminationItems(run, terminal)
  const sealedPending = run.termination?.unresolvedAtSeal.length
  return (
    <>
      <Descriptions
        bordered
        column={isStandaloneMode() ? { xs: 1, sm: 1, md: 2, lg: 2, xl: 2, xxl: 2 } : 2}
        size="small"
        items={[
          { key: 'code', label: t('durable.code'), children: run.processCode },
          {
            key: 'version',
            label: t('durable.version'),
            children: run.version ?? t('durable.inline'),
          },
          {
            key: 'status',
            label: t('durable.status'),
            children: isStandaloneMode() ? <DemoStatus run={run} /> : <Tag>{run.status}</Tag>,
          },
          {
            key: 'control',
            label: t('durable.control'),
            children: isStandaloneMode() ? (
              <DemoControl run={run} />
            ) : (
              `${run.control.state} · ${run.control.revision}`
            ),
          },
          ...terminationItems,
          {
            key: 'active',
            label: t('durable.active'),
            children: `${run.activeWork.waits} Wait / ${run.activeWork.timers} Timer / ${run.activeWork.effects} Effect`,
          },
          {
            key: 'unknown',
            label: t('durable.unknownEffects'),
            children: run.activeWork.unknownEffects,
          },
          {
            key: 'created',
            label: t('durable.created'),
            children: isStandaloneMode() ? formatDateTime(run.createdAt) : run.createdAt,
          },
        ]}
      />
      {run.retry && <RunRetryDiagnostic retry={run.retry} />}
      {run.termination && !terminal && <Alert type="warning" title={t('durable.draining')} />}
      {terminal && sealedPending !== undefined && (
        <Typography.Paragraph type="secondary">{t('durable.sealHistory')}</Typography.Paragraph>
      )}
      {terminal && run.activeWork.unknownEffects > 0 && (
        <Alert
          type="warning"
          title={t('durable.sealedUncertain')}
          description={t('durable.sealedUncertainExplanation')}
        />
      )}
      {run.errorMessage && (
        <Alert type="error" title={run.errorCode} description={run.errorMessage} />
      )}
    </>
  )
}

function ActiveWork({
  work,
  error,
  loading,
  retry,
  more,
  operatorEnabled,
  setOperation,
}: {
  work: ReturnType<typeof useDurableRunData>['work']
  error: string | null
  loading: boolean
  retry: () => Promise<void>
  more: (kind: 'work' | 'timeline') => Promise<void>
  operatorEnabled: boolean
  setOperation: (effect: DurableWork['effect']) => void
}) {
  const { t } = useTranslation()
  if (isStandaloneMode() && !error && work && !work.items.length) return null
  return (
    <section aria-label={t('durable.active')}>
      <Typography.Title level={4}>{t('durable.active')}</Typography.Title>
      {error !== null && (
        <Alert
          type="error"
          showIcon
          title={t('durable.workUnavailable')}
          description={error}
          action={
            <Button loading={loading} onClick={() => void retry()}>
              {t('common.retry')}
            </Button>
          }
        />
      )}
      {error !== null && work && (
        <Typography.Paragraph type="secondary">
          {t('durable.lastSuccessfulPage')}
        </Typography.Paragraph>
      )}
      {!work && loading && error === null && (
        <Typography.Paragraph role="status">{t('durable.loadingList')}</Typography.Paragraph>
      )}
      {work && (
        <Table<DurableWork>
          size="small"
          pagination={false}
          dataSource={work.items}
          loading={loading}
          scroll={{ x: 'max-content' }}
          rowKey={(row) => {
            const occurrence = row.effect ?? row.waitOccurrence ?? row.timer
            return `${row.kind}:${occurrence?.frontierId}:${occurrence?.elementId}:${occurrence?.occurrenceSequence}`
          }}
          columns={[
            { title: t('durable.kind'), dataIndex: 'kind' },
            {
              title: t('durable.occurrence'),
              render: (_, row) => {
                const occurrence = row.effect ?? row.waitOccurrence ?? row.timer
                return (
                  <Space orientation="vertical" size={0}>
                    {row.effect && (
                      <Typography.Text copyable>{row.effect.effectId}</Typography.Text>
                    )}
                    <Typography.Text copyable>
                      {`${occurrence?.frontierId ?? '-'} · #${occurrence?.occurrenceSequence ?? '-'}`}
                    </Typography.Text>
                  </Space>
                )
              },
            },
            {
              title: t('durable.element'),
              render: (_, row) =>
                String((row.effect ?? row.waitOccurrence ?? row.timer)?.elementId ?? ''),
            },
            { title: t('durable.status'), render: (_, row) => row.effect?.status ?? '-' },
            {
              title: t('durable.unknownSince'),
              render: (_, row) => row.effect?.unknownSince ?? '-',
            },
            {
              title: t('durable.event'),
              render: (_, row) => String(row.waitOccurrence?.event ?? '-'),
            },
            {
              title: t('durable.dueAt'),
              render: (_, row) => String((row.timer ?? row.waitOccurrence)?.dueAt ?? '-'),
            },
            { title: t('durable.review'), render: (_, row) => row.effect?.reviewReason ?? '-' },
            {
              title: t('durable.actions'),
              render: (_, row) =>
                operatorEnabled &&
                row.effect?.reviewRequiredAt && (
                  <Button onClick={() => setOperation(row.effect)}>{t('durable.resolve')}</Button>
                ),
            },
          ]}
        />
      )}
      {work?.nextCursor && error === null && (
        <Button disabled={loading} onClick={() => void more('work')}>
          {t('durable.more')}
        </Button>
      )}
    </section>
  )
}

function DefinitionPanel({ definition }: { definition: DurableDefinition }) {
  const { t } = useTranslation()
  return (
    <Collapse
      items={[
        {
          key: 'definition',
          label: t('durable.actualDefinition'),
          children: (
            <>
              <Typography.Paragraph type="secondary">
                {t('durable.rootDefinitionExplanation')}
              </Typography.Paragraph>
              <Typography.Paragraph copyable>{definition.definitionDigest}</Typography.Paragraph>
              {definition.aliasOrigin && (
                <Typography.Paragraph>
                  {definition.aliasOrigin.alias} · r{definition.aliasOrigin.revision} ·{' '}
                  {definition.aliasOrigin.target} · {definition.aliasOrigin.selectionReason}
                </Typography.Paragraph>
              )}
              <pre style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>
                {definition.xml}
              </pre>
            </>
          ),
        },
      ]}
    />
  )
}

function OperationDialog({
  runId,
  operations,
}: {
  runId: string
  operations: ReturnType<typeof useDurableRunOperations>
}) {
  const { t } = useTranslation()
  const { operation, setOperation, busy, form, operate } = operations
  return (
    <Modal
      open={!!operation}
      title={t(operation?.kind === 'control' ? `durable.${operation.action}` : 'durable.resolve')}
      onCancel={() => {
        if (!busy) setOperation(undefined)
      }}
      onOk={() => void operate()}
      confirmLoading={busy}
    >
      <Descriptions
        column={1}
        size="small"
        items={[
          {
            key: 'run',
            label: t('durable.run'),
            children: <Typography.Text copyable>{runId}</Typography.Text>,
          },
          ...(operation?.kind === 'effect'
            ? [
                {
                  key: 'effect',
                  label: 'Effect ID',
                  children: <Typography.Text copyable>{operation.effectId}</Typography.Text>,
                },
                {
                  key: 'review',
                  label: t('durable.reviewRevision'),
                  children: operation.expectedReviewRevision,
                },
              ]
            : operation?.kind === 'control' && operation.action !== 'cancel'
              ? [
                  {
                    key: 'controlRevision',
                    label: t('durable.controlRevision'),
                    children: operation.expectedControlRevision,
                  },
                ]
              : []),
        ]}
      />
      <Alert
        type="warning"
        title={t(
          operation?.kind === 'control' ? 'durable.controlExplanation' : 'durable.effectExplanation'
        )}
      />
      <Form form={form} layout="vertical">
        {operation?.kind === 'effect' && (
          <>
            <Form.Item name="decision" label={t('durable.decision')} rules={[{ required: true }]}>
              <Select
                options={['CONFIRM_SUCCEEDED', 'CONFIRM_NOT_EXECUTED_RETRY', 'FAIL_RUN'].map(
                  (value) => ({
                    value,
                    label: isStandaloneMode() ? <DemoDecision decision={value} /> : value,
                  })
                )}
              />
            </Form.Item>
            <Form.Item name="result" label={t('durable.confirmedResult')}>
              <Input.TextArea rows={3} />
            </Form.Item>
          </>
        )}
        {(operation?.kind !== 'control' || operation.action !== 'cancel') && (
          <Form.Item
            name="reason"
            label={t('durable.reason')}
            rules={[{ required: true, whitespace: true }]}
          >
            <Input.TextArea />
          </Form.Item>
        )}
      </Form>
    </Modal>
  )
}

export function DurableRunDetails({
  runId,
  capabilities,
}: {
  runId: string
  capabilities: ExecutionCapabilities
}) {
  const { t } = useTranslation()
  const detail = useDurableRunData(runId)
  const operations = useDurableRunOperations(runId, detail)
  const { run, definition, work, pageErrors, result, error, loading, retry, more } = detail
  const { setOperation } = operations
  return (
    <Space
      size={isStandaloneMode() ? 18 : undefined}
      className={isStandaloneMode() ? styles.detail : undefined}
      orientation="vertical"
      style={{ width: '100%' }}
    >
      <RunHeading
        detail={detail}
        operations={operations}
        capabilities={capabilities}
        runId={runId}
      />
      {error && <Alert type="error" title={error} />}
      {isStandaloneMode() && (
        <DemoRunPanel
          detail={detail}
          enabled={capabilities.operatorEnabled}
          review={setOperation}
        />
      )}
      {run && <RunSummary run={run} />}
      {result && (
        <Collapse
          defaultActiveKey={isStandaloneMode() ? ['result'] : undefined}
          items={[
            {
              key: 'result',
              label: `${t('durable.result')} · ${result.outcome}`,
              children: (
                <pre style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>
                  {result.json}
                </pre>
              ),
            },
          ]}
        />
      )}
      <ActiveWork
        work={work}
        error={pageErrors.work}
        loading={loading}
        retry={() => retry('work')}
        more={more}
        operatorEnabled={capabilities.operatorEnabled}
        setOperation={setOperation}
      />
      <RunTimeline detail={detail} />
      {definition && <DefinitionPanel definition={definition} />}
      <OperationDialog runId={runId} operations={operations} />
    </Space>
  )
}

function RunHeading({
  detail,
  operations,
  capabilities,
  runId,
}: Parameters<typeof RunActions>[0] & { runId: string }) {
  const { t } = useTranslation()
  const controls = (
    <RunActions detail={detail} operations={operations} capabilities={capabilities} />
  )
  if (isStandaloneMode())
    return (
      <div className={styles.heading}>
        {detail.run && <DemoRunHeader run={detail.run} />}
        {controls}
      </div>
    )
  return (
    <>
      <Typography.Title level={3}>
        {t('durable.run')} <Typography.Text copyable>{runId}</Typography.Text>
      </Typography.Title>
      <Alert type="info" title={t('durable.ambiguous')} description={t('durable.retention')} />
      {controls}
    </>
  )
}

function RunTimeline({ detail }: { detail: ReturnType<typeof useDurableRunData> }) {
  const { t } = useTranslation()
  const { timeline, loading, retry, more, pageErrors } = detail
  return (
    <section aria-label={t('durable.timeline')}>
      <Typography.Title level={4}>{t('durable.timeline')}</Typography.Title>
      <Typography.Paragraph type="secondary">
        {t('durable.timelineExplanation')}
      </Typography.Paragraph>
      {pageErrors.timeline !== null && (
        <Alert
          type="error"
          showIcon
          title={t('durable.timelineUnavailable')}
          description={pageErrors.timeline}
          action={
            <Button loading={loading} onClick={() => void retry('timeline')}>
              {t('common.retry')}
            </Button>
          }
        />
      )}
      {pageErrors.timeline !== null && timeline && (
        <Typography.Paragraph type="secondary">
          {t('durable.lastSuccessfulPage')}
        </Typography.Paragraph>
      )}
      {!timeline && loading && pageErrors.timeline === null && (
        <Typography.Paragraph role="status">{t('durable.loadingList')}</Typography.Paragraph>
      )}
      {timeline && (
        <Table
          size="small"
          pagination={false}
          loading={loading}
          scroll={isStandaloneMode() ? { x: 510 } : undefined}
          dataSource={timeline.items}
          rowKey="sequence"
          columns={[
            { title: '#', dataIndex: 'sequence' },
            {
              title: t('durable.event'),
              dataIndex: 'eventCode',
              render: isStandaloneMode() ? (code: string) => <DemoEvent code={code} /> : undefined,
            },
            {
              title: t('durable.created'),
              dataIndex: 'recordedAt',
              render: isStandaloneMode() ? formatDateTime : undefined,
            },
          ]}
        />
      )}
      {timeline?.nextCursor && pageErrors.timeline === null && (
        <Button disabled={loading} onClick={() => void more('timeline')}>
          {t('durable.more')}
        </Button>
      )}
    </section>
  )
}

function RunActions({
  detail,
  operations,
  capabilities,
}: {
  detail: ReturnType<typeof useDurableRunData>
  operations: ReturnType<typeof useDurableRunOperations>
  capabilities: ExecutionCapabilities
}) {
  const { t } = useTranslation()
  const { run, loading, load, readResult } = detail
  const { setOperation } = operations
  const terminal = run && ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(run.status)
  return (
    <Space wrap>
      <Button loading={loading} onClick={() => void load()}>
        {t('durable.refresh')}
      </Button>
      {capabilities.resultsEnabled && (
        <Button onClick={() => void readResult()}>{t('durable.readResult')}</Button>
      )}
      {capabilities.operatorEnabled &&
        run &&
        !terminal &&
        (!isStandaloneMode() || !run.termination) && (
          <>
            <Button
              onClick={() => setOperation(run.control.state === 'ACTIVE' ? 'pause' : 'resume')}
            >
              {t(run.control.state === 'ACTIVE' ? 'durable.pause' : 'durable.resume')}
            </Button>
            <Button danger onClick={() => setOperation('cancel')}>
              {t('durable.cancel')}
            </Button>
          </>
        )}
    </Space>
  )
}
