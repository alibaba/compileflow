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
import type { TFunction } from 'i18next'
import { lazy, Suspense, useId } from 'react'
import { useTranslation } from 'react-i18next'

import type { DurableDefinition, DurableRun, DurableWork } from '@/shared/api/durable'
import type { ExecutionCapabilities } from '@/shared/api/execution'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import { useMediaQuery } from '@/shared/hooks/useMediaQuery'
import { formatDateTime } from '@/shared/i18n/dateTime'

import {
  DemoDecision,
  DemoEvent,
  DemoRunPanel,
  DemoRunHeader,
  DemoStatus,
  DemoControl,
} from './DurableDemo'
import demoStyles from './DurableDemo.module.css'
import { DurableRecordList, type DurableRecord } from './DurableRecordList'
import styles from './DurableRunDetails.module.css'
import { useDurableRunData } from './useDurableRunData'
import { useDurableRunOperations } from './useDurableRunOperations'

const DurableRunLens = lazy(() => import('./DurableRunLens'))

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
        column={{ xs: 1, sm: 1, md: 1, lg: 2 }}
        size="small"
        items={[
          { key: 'reason', label: t('durable.retryReason'), children: t(reason), span: 'filled' },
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
            span: 'filled',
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
        column={{ xs: 1, sm: 1, md: 1, lg: 2 }}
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
      {terminal && sealedPending !== undefined && (
        <Typography.Paragraph type="secondary">{t('durable.sealHistory')}</Typography.Paragraph>
      )}
    </>
  )
}

/** Critical state must be visible before the potentially large execution diagram. */
function RunDiagnostics({ run }: { run: DurableRun }) {
  const { t } = useTranslation()
  const terminal = ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(run.status)
  return (
    <>
      {run.retry && <RunRetryDiagnostic retry={run.retry} />}
      {run.termination && !terminal && (
        <Alert type="warning" showIcon title={t('durable.draining')} />
      )}
      {terminal && run.activeWork.unknownEffects > 0 && (
        <Alert
          type="warning"
          showIcon
          title={t('durable.sealedUncertain')}
          description={t('durable.sealedUncertainExplanation')}
        />
      )}
      {run.errorMessage && (
        <Alert type="error" showIcon title={run.errorCode} description={run.errorMessage} />
      )}
    </>
  )
}

function workIdentity(row: DurableWork) {
  const occurrence = row.effect ?? row.waitOccurrence ?? row.timer
  return `${row.kind}:${occurrence?.frontierId}:${occurrence?.elementId}:${occurrence?.occurrenceSequence}`
}

type ReviewEffect = (effect: NonNullable<DurableWork['effect']>) => void

function WorkReviewAction({
  row,
  onReviewEffect,
}: {
  row: DurableWork
  onReviewEffect?: ReviewEffect
}) {
  const { t } = useTranslation()
  const effect = row.effect
  if (!effect?.reviewRequiredAt || !onReviewEffect) return null
  return <Button onClick={() => onReviewEffect(effect)}>{t('durable.resolve')}</Button>
}

function effectFields(
  effect: NonNullable<DurableWork['effect']>,
  t: TFunction
): DurableRecord['fields'] {
  return [
    { key: 'status', label: t('durable.lensEffectStatus'), value: effect.status },
    ...(effect.unknownSince
      ? [{ key: 'unknown', label: t('durable.unknownSince'), value: effect.unknownSince }]
      : []),
    ...(effect.reviewReason
      ? [{ key: 'review', label: t('durable.review'), value: effect.reviewReason }]
      : []),
  ]
}

function waitFields(
  row: Exclude<DurableWork, { kind: 'EFFECT' }>,
  t: TFunction
): DurableRecord['fields'] {
  const dueAt = (row.timer ?? row.waitOccurrence).dueAt
  return [
    ...(row.waitOccurrence?.event
      ? [{ key: 'event', label: t('durable.event'), value: row.waitOccurrence.event }]
      : []),
    ...(dueAt ? [{ key: 'due', label: t('durable.dueAt'), value: dueAt }] : []),
  ]
}

function workRecord(row: DurableWork, t: TFunction, onReviewEffect?: ReviewEffect): DurableRecord {
  const occurrence = row.effect ?? row.waitOccurrence ?? row.timer
  const identity = {
    key: 'occurrence',
    label: t('durable.occurrence'),
    value: (
      <Typography.Text
        copyable
      >{`${occurrence.frontierId} · #${occurrence.occurrenceSequence}`}</Typography.Text>
    ),
  }
  return {
    key: workIdentity(row),
    title: occurrence.elementId,
    status: <Tag>{row.kind}</Tag>,
    fields:
      row.kind === 'EFFECT'
        ? [
            {
              key: 'effect',
              label: 'Effect ID',
              value: <Typography.Text copyable>{row.effect.effectId}</Typography.Text>,
            },
            identity,
            ...effectFields(row.effect, t),
          ]
        : [identity, ...waitFields(row, t)],
    action:
      row.effect?.reviewRequiredAt && onReviewEffect ? (
        <WorkReviewAction row={row} onReviewEffect={onReviewEffect} />
      ) : undefined,
  }
}

function CompactWorkList({
  rows,
  loading,
  onReviewEffect,
}: {
  rows: DurableWork[]
  loading: boolean
  onReviewEffect?: ReviewEffect
}) {
  const { t } = useTranslation()
  return (
    <DurableRecordList
      label={t('durable.active')}
      loading={loading}
      emptyText={t('durable.noResults')}
      records={rows.map((row) => workRecord(row, t, onReviewEffect))}
    />
  )
}

function ActiveWork({
  work,
  error,
  loading,
  refreshing,
  retry,
  more,
  onReviewEffect,
}: {
  work: ReturnType<typeof useDurableRunData>['work']
  error: string | null
  loading: boolean
  refreshing: boolean
  retry: () => Promise<void>
  more: (kind: 'work' | 'timeline') => Promise<void>
  onReviewEffect?: (effect: NonNullable<DurableWork['effect']>) => void
}) {
  const { t } = useTranslation()
  const compact = useMediaQuery('(max-width: 767px)')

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
            <Button loading={loading} disabled={refreshing} onClick={() => void retry()}>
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
      {work &&
        (compact ? (
          <CompactWorkList rows={work.items} loading={loading} onReviewEffect={onReviewEffect} />
        ) : (
          <Table<DurableWork>
            size="small"
            pagination={false}
            dataSource={work.items}
            loading={loading}
            scroll={{ x: 'max-content' }}
            rowKey={workIdentity}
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
              {
                title: t('durable.lensEffectStatus'),
                render: (_, row) => row.effect?.status ?? '-',
              },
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
                render: (_, row) => <WorkReviewAction row={row} onReviewEffect={onReviewEffect} />,
              },
            ]}
          />
        ))}
      {work?.nextCursor && error === null && (
        <Button disabled={loading || refreshing} onClick={() => void more('work')}>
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

function OperationReviewDetails({
  runId,
  operation,
}: {
  runId: string
  operation: ReturnType<typeof useDurableRunOperations>['operation']
}) {
  const { t } = useTranslation()
  return (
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
  const decision = Form.useWatch('decision', form)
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
      <OperationReviewDetails runId={runId} operation={operation} />
      <Alert
        type="warning"
        title={t(
          operation?.kind === 'control' ? 'durable.controlExplanation' : 'durable.effectExplanation'
        )}
      />
      <Form form={form} layout="vertical" className={styles.operationForm}>
        {operation?.kind === 'effect' && (
          <>
            <Form.Item name="decision" label={t('durable.decision')} rules={[{ required: true }]}>
              <Select
                options={['CONFIRM_SUCCEEDED', 'CONFIRM_NOT_EXECUTED_RETRY', 'FAIL_RUN'].map(
                  (value) => ({
                    value,
                    label: isStandaloneMode() ? (
                      <DemoDecision decision={value} />
                    ) : (
                      t(`durable.decision.${value}`)
                    ),
                  })
                )}
              />
            </Form.Item>
            {decision === 'CONFIRM_SUCCEEDED' && (
              <Form.Item name="result" label={t('durable.confirmedResult')} preserve={false}>
                <Input.TextArea
                  rows={3}
                  placeholder="{}"
                  spellCheck={false}
                  className={styles.resultInput}
                />
              </Form.Item>
            )}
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

function RunLensSection({
  definition,
  runId,
  work,
  error,
  loading,
  onReviewEffect,
}: {
  definition: DurableDefinition | null
  runId: string
  work: { items: DurableWork[]; nextCursor: string | null } | null
  error: string | null
  loading: boolean
  onReviewEffect?: (effect: NonNullable<DurableWork['effect']>) => void
}) {
  const { t } = useTranslation()
  if (!definition || definition.runId !== runId) return null
  return (
    <Suspense
      fallback={
        <Typography.Paragraph role="status">{t('durable.lensLoading')}</Typography.Paragraph>
      }
    >
      <DurableRunLens
        definition={definition}
        work={work}
        error={error}
        loading={loading}
        onReviewEffect={onReviewEffect}
      />
    </Suspense>
  )
}

function resolveRunPanelState(
  runId: string,
  detail: ReturnType<typeof useDurableRunData>,
  operations: ReturnType<typeof useDurableRunOperations>,
  operatorEnabled: boolean
) {
  const workLoading = detail.pageLoading.work
  const onReviewEffect =
    operatorEnabled &&
    detail.run?.runId === runId &&
    !operations.busy &&
    !detail.loading &&
    !workLoading &&
    detail.pageErrors.work === null
      ? operations.setOperation
      : undefined
  return { workLoading, onReviewEffect }
}

type RunSection = { id: string; label: string; reviewCount?: number }

function RunSectionNavigation({ sections }: { sections: RunSection[] }) {
  const { t } = useTranslation()
  return (
    <nav className={styles.sectionNav} aria-label={t('durable.sectionNavigation')}>
      {sections.map(({ id, label, reviewCount }) => (
        <button
          key={id}
          type="button"
          aria-controls={id}
          onClick={() => {
            const target = document.getElementById(id)
            target?.focus({ preventScroll: true })
            target?.scrollIntoView({ block: 'start', behavior: 'instant' })
          }}
        >
          {label}
          {reviewCount !== undefined && reviewCount > 0 && (
            <span className={styles.reviewCount}>
              {t('durable.reviewCount', { count: reviewCount })}
            </span>
          )}
        </button>
      ))}
    </nav>
  )
}

type RunSections = {
  lens: string
  work: string
  events: string
  result: string
  details: string
}

type RunDetailData = ReturnType<typeof useDurableRunData>

function runSectionLinks(
  sections: RunSections,
  runId: string,
  detail: RunDetailData,
  t: TFunction
): RunSection[] {
  const { run, definition, result } = detail
  return [
    {
      id: sections.work,
      label: t('durable.active'),
      // Counts describe the fetched run summary, not the currently loaded work page.
      reviewCount:
        run?.runId === runId && !detail.loading ? run.activeWork.reviewRequiredEffects : undefined,
    },
    { id: sections.events, label: t('durable.timeline') },
    ...(definition?.runId === runId ? [{ id: sections.lens, label: t('durable.lensTitle') }] : []),
    ...(result ? [{ id: sections.result, label: t('durable.result') }] : []),
    ...(run || definition ? [{ id: sections.details, label: t('durable.runDetails') }] : []),
  ]
}

function RunHeading({
  runId,
  run,
  sectionLinks,
  onOpenProcess,
}: {
  runId: string
  run: DurableRun | null
  sectionLinks: RunSection[]
  onOpenProcess?: (code: string) => void
}) {
  const { t } = useTranslation()
  return (
    <>
      <section className={styles.runHeading}>
        <div className={styles.runTitle}>
          <Typography.Title level={3}>{run?.processCode ?? t('durable.run')}</Typography.Title>
          {run && (
            <span className={styles.runState} data-status={run.status}>
              {t(`studio.runStatus.${run.status}`)}
            </span>
          )}
        </div>
        <Typography.Text type="secondary" className={styles.runId} copyable>
          {runId}
        </Typography.Text>
        {run && (
          <div className={styles.runIdentity}>
            <span>
              {t('durable.version')} · {run.version ?? '—'}
            </span>
            {onOpenProcess && (
              <Button
                size="small"
                type="link"
                title={t('studio.runIdentityHelp')}
                onClick={() => onOpenProcess(run.processCode)}
              >
                {t('process.management')}
              </Button>
            )}
          </div>
        )}
        <RunSectionNavigation sections={sectionLinks} />
      </section>
      {!run ? (
        <Alert type="info" title={t('durable.ambiguous')} description={t('durable.retention')} />
      ) : (
        <details className={styles.identityHelp}>
          <summary>{t('studio.runIdentityHelp')}</summary>
          <p>{t('durable.ambiguous')}</p>
          <p>{t('durable.retention')}</p>
        </details>
      )}
    </>
  )
}

function RunDetailSections({
  runId,
  sections,
  detail,
  workLoading,
  onReviewEffect,
}: {
  runId: string
  sections: RunSections
  detail: RunDetailData
  workLoading: boolean
  onReviewEffect?: ReviewEffect
}) {
  const { t } = useTranslation()
  const { run, definition, work, pageErrors, result, retry, more } = detail
  const demo = isStandaloneMode()
  const summary = run && <RunSummary run={run} />
  const source = definition && <DefinitionPanel definition={definition} />
  const activeWork = (
    <ActiveWork
      work={work}
      error={pageErrors.work}
      loading={workLoading}
      refreshing={detail.loading}
      retry={() => retry('work')}
      more={more}
      onReviewEffect={onReviewEffect}
    />
  )
  const output = result && (
    <Collapse
      defaultActiveKey={demo ? ['result'] : undefined}
      items={[
        {
          key: 'result',
          label: `${t('durable.result')} · ${result.outcome}`,
          children: (
            <pre style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{result.json}</pre>
          ),
        },
      ]}
    />
  )
  if (demo) {
    return (
      <Space orientation="vertical" size={18} style={{ width: '100%' }}>
        {summary}
        {output}
        {(pageErrors.work || !work || work.items.length > 0) && activeWork}
        <TimelinePanel detail={detail} />
        {source}
      </Space>
    )
  }
  return (
    <>
      <div id={sections.work} tabIndex={-1} className={styles.anchorSection}>
        {activeWork}
      </div>
      <div id={sections.events} tabIndex={-1} className={styles.anchorSection}>
        <TimelinePanel detail={detail} />
      </div>
      {definition?.runId === runId && (
        <div id={sections.lens} tabIndex={-1} className={styles.anchorSection}>
          <RunLensSection
            definition={definition}
            runId={runId}
            work={work}
            error={pageErrors.work}
            loading={workLoading}
            onReviewEffect={onReviewEffect}
          />
        </div>
      )}
      {output && (
        <div id={sections.result} tabIndex={-1} className={styles.anchorSection}>
          {output}
        </div>
      )}
      {(run || definition) && (
        <div id={sections.details} tabIndex={-1} className={styles.anchorSection}>
          <Typography.Title level={4}>{t('durable.runDetails')}</Typography.Title>
          {summary}
          {source}
        </div>
      )}
    </>
  )
}

export function DurableRunDetails({
  runId,
  capabilities,
  onOpenProcess,
}: {
  runId: string
  capabilities: ExecutionCapabilities
  onOpenProcess?: (code: string) => void
}) {
  const { t } = useTranslation()
  const detail = useDurableRunData(runId)
  const operations = useDurableRunOperations(runId, detail)
  const { run, error } = detail
  const { workLoading, onReviewEffect } = resolveRunPanelState(
    runId,
    detail,
    operations,
    capabilities.operatorEnabled
  )
  const sectionPrefix = useId()
  const sections = {
    lens: `${sectionPrefix}-lens`,
    work: `${sectionPrefix}-work`,
    events: `${sectionPrefix}-events`,
    result: `${sectionPrefix}-result`,
    details: `${sectionPrefix}-details`,
  }
  const demo = isStandaloneMode()
  const actions = <RunActions detail={detail} operations={operations} capabilities={capabilities} />
  return (
    <Space
      orientation="vertical"
      style={{ width: '100%' }}
      size={demo ? 18 : undefined}
      className={demo ? demoStyles.detail : undefined}
    >
      {demo ? (
        <div className={demoStyles.heading}>
          {run && <DemoRunHeader run={run} />}
          {actions}
        </div>
      ) : (
        <>
          <RunHeading
            runId={runId}
            run={run}
            sectionLinks={runSectionLinks(sections, runId, detail, t)}
            onOpenProcess={onOpenProcess}
          />
          {actions}
        </>
      )}
      {error && <Alert type="error" title={error} />}
      {run && <RunDiagnostics run={run} />}
      {demo && (
        <DemoRunPanel detail={detail} enabled={!!onReviewEffect} review={operations.setOperation} />
      )}
      <RunDetailSections
        runId={runId}
        sections={sections}
        detail={detail}
        workLoading={workLoading}
        onReviewEffect={onReviewEffect}
      />
      <OperationDialog runId={runId} operations={operations} />
    </Space>
  )
}

function TimelinePanel({ detail }: { detail: ReturnType<typeof useDurableRunData> }) {
  const { t } = useTranslation()
  const { timeline, retry, more, loading: refreshing } = detail
  const error = detail.pageErrors.timeline
  const timelineLoading = detail.pageLoading.timeline
  const eventLabel = (code: string) => (isStandaloneMode() ? <DemoEvent code={code} /> : code)
  const recordedAt = (time: string) => (isStandaloneMode() ? formatDateTime(time) : time)
  const compact = useMediaQuery('(max-width: 767px)')
  return (
    <section aria-label={t('durable.timeline')}>
      <Typography.Title level={4}>{t('durable.timeline')}</Typography.Title>
      <Typography.Paragraph type="secondary">
        {t('durable.timelineExplanation')}
      </Typography.Paragraph>
      {error !== null && (
        <Alert
          type="error"
          showIcon
          title={t('durable.timelineUnavailable')}
          description={error}
          action={
            <Button
              loading={timelineLoading}
              disabled={refreshing}
              onClick={() => void retry('timeline')}
            >
              {t('common.retry')}
            </Button>
          }
        />
      )}
      {error !== null && timeline && (
        <Typography.Paragraph type="secondary">
          {t('durable.lastSuccessfulPage')}
        </Typography.Paragraph>
      )}
      {!timeline && timelineLoading && error === null && (
        <Typography.Paragraph role="status">{t('durable.loadingList')}</Typography.Paragraph>
      )}
      {timeline &&
        (compact ? (
          <DurableRecordList
            label={t('durable.timeline')}
            loading={timelineLoading}
            emptyText={t('durable.noResults')}
            records={timeline.items.map((event) => ({
              key: event.sequence,
              title: eventLabel(event.eventCode),
              fields: [
                { key: 'sequence', label: '#', value: event.sequence },
                {
                  key: 'recorded',
                  label: t('durable.created'),
                  value: recordedAt(event.recordedAt),
                },
              ],
            }))}
          />
        ) : (
          <Table
            size="small"
            pagination={false}
            loading={timelineLoading}
            dataSource={timeline.items}
            rowKey="sequence"
            columns={[
              { title: '#', dataIndex: 'sequence' },
              { title: t('durable.event'), dataIndex: 'eventCode', render: eventLabel },
              { title: t('durable.created'), dataIndex: 'recordedAt', render: recordedAt },
            ]}
          />
        ))}
      {timeline?.nextCursor && error === null && (
        <Button disabled={timelineLoading || refreshing} onClick={() => void more('timeline')}>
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
  const controlDisabled = loading || operations.busy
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
              disabled={controlDisabled}
              onClick={() => setOperation(run.control.state === 'ACTIVE' ? 'pause' : 'resume')}
            >
              {t(run.control.state === 'ACTIVE' ? 'durable.pause' : 'durable.resume')}
            </Button>
            <Button danger disabled={controlDisabled} onClick={() => setOperation('cancel')}>
              {t('durable.cancel')}
            </Button>
          </>
        )}
    </Space>
  )
}
