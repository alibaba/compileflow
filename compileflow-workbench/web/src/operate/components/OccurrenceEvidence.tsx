import { Button } from 'antd'
import { useTranslation } from 'react-i18next'

import type { DurableWork } from '@/shared/api/durable'
import { useNodeDisplayLabel } from '@/shared/processes/presentation/useNodeDisplayLabel'
import type { ProcessNode } from '@/shared/processes/types/flowDefinition'

import styles from './DurableRunLens.module.css'
import type { ActiveOccurrence } from './runLensProjection'

interface EvidenceFact {
  label: string
  value: string
}

function fact(label: string, value: unknown): EvidenceFact[] {
  if (typeof value === 'string' && value.trim()) return [{ label, value }]
  if (typeof value === 'number' && Number.isSafeInteger(value) && value >= 0)
    return [{ label, value: String(value) }]
  return []
}

/** Explicitly expose only fields already disclosed by the active-work endpoint. */
export function occurrenceFacts(item: ActiveOccurrence): EvidenceFact[] {
  const row = item.work
  const common = [
    ...fact('durable.lensFrontier', item.frontierId),
    ...fact('durable.lensSequence', item.sequence),
  ]
  if (row.kind === 'WAIT')
    return [
      ...common,
      ...fact('durable.event', row.waitOccurrence.event),
      ...fact('durable.lensCreatedAt', row.waitOccurrence.createdAt),
      ...fact('durable.dueAt', row.waitOccurrence.dueAt),
    ]
  if (row.kind === 'TIMER')
    return [
      ...common,
      ...fact('durable.lensCreatedAt', row.timer.createdAt),
      ...fact('durable.dueAt', row.timer.dueAt),
    ]
  const effect = row.effect
  return [
    ...common,
    ...fact('durable.lensEffectId', effect.effectId),
    ...fact('durable.lensEffectStatus', effect.status),
    ...fact('durable.lensReadiness', effect.readinessCode),
    ...fact('durable.lensDispatchAttempts', effect.dispatchAttempts),
    ...fact('durable.lensReconcileAttempts', effect.reconcileAttempts),
    ...fact('durable.unknownSince', effect.unknownSince),
    ...fact('durable.lensNextAttempt', effect.nextAttemptAt),
    ...fact('durable.lensReviewAt', effect.reviewRequiredAt),
    ...fact('durable.reason', effect.reviewReason),
    ...fact('durable.reviewRevision', effect.reviewRevision),
  ]
}

export function OccurrenceEvidence({
  node,
  occurrence,
  ready,
  missingOccurrence,
  onReviewEffect,
}: {
  node: ProcessNode
  occurrence?: ActiveOccurrence
  ready: boolean
  missingOccurrence: boolean
  onReviewEffect?: (effect: NonNullable<DurableWork['effect']>) => void
}) {
  const { t } = useTranslation()
  const type = useNodeDisplayLabel(node.type)
  const name = useNodeDisplayLabel(node.type, node.name)
  const effect = occurrence?.work.kind === 'EFFECT' ? occurrence.work.effect : undefined
  return (
    <section className={styles.selectedEvidence} aria-label={t('durable.lensSelection')}>
      <small>{type}</small>
      <strong>{name}</strong>
      <code>{node.id}</code>
      {occurrence ? (
        <>
          <span className={styles.evidenceReason}>
            {t(
              occurrence.kind === 'WAIT'
                ? 'durable.lensWaitReason'
                : occurrence.kind === 'TIMER'
                  ? 'durable.lensTimerReason'
                  : 'durable.lensEffectReason'
            )}
          </span>
          <dl>
            {occurrenceFacts(occurrence).map(({ label, value }) => (
              <div key={label}>
                <dt>{t(label)}</dt>
                <dd>{value}</dd>
              </div>
            ))}
          </dl>
          {effect && <p>{t('durable.lensEffectOperations')}</p>}
          {ready && effect?.reviewRequiredAt && onReviewEffect && (
            <Button size="small" onClick={() => onReviewEffect(effect)}>
              {t('durable.resolve')}
            </Button>
          )}
        </>
      ) : (
        <p>
          {t(
            !ready
              ? 'durable.lensWorkUnavailable'
              : missingOccurrence
                ? 'durable.lensOccurrenceMissing'
                : 'durable.lensNoNodeEvidence'
          )}
        </p>
      )}
    </section>
  )
}
