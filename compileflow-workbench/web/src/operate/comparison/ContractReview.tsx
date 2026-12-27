import { Pagination, Tag } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'

import styles from '@/operate/components/PublishedVersionReview.module.css'
import { usePaginationItemRender } from '@/shared/hooks/usePaginationItemRender'

import type { AcceptanceContract, AcceptanceProbe, AcceptanceRule } from './contract'

const PAGE_SIZE = 5
const colors = { PASS: 'success', FAIL: 'error', INCOMPLETE: 'warning' }

export function VerdictTag({
  status,
  overall = false,
}: {
  status: AcceptanceContract['status']
  overall?: boolean
}) {
  const { t } = useTranslation()
  return (
    <Tag color={colors[status]}>
      {t(overall ? `comparison.overall.${status}` : `comparison.rule.${status}`)}
    </Tag>
  )
}

type Result = { probe: AcceptanceProbe; rule: AcceptanceRule }

function Counterexample({ probe, rule }: Result) {
  const { t } = useTranslation()
  const example = rule.firstViolation
  if (!example) return null
  const { sample, before, after, at, previous, previousAt, conflictingCases } = example
  return (
    <div className={styles.panel}>
      <strong>{t('comparison.firstViolation', { sample })}</strong>
      {conflictingCases.length > 0 && (
        <p>
          {t('comparison.conflictingCases', {
            cases: conflictingCases.map((n) => `#${n}`).join(' → '),
          })}
        </p>
      )}
      {after === null ? (
        <p>{t('comparison.masked')}</p>
      ) : previous !== null ? (
        <>
          <div className={styles.pair}>
            <div>
              <bdi>{probe.vary}</bdi>
              <code>
                {previousAt} → {at}
              </code>
            </div>
            <div>
              <bdi>{rule.field}</bdi> · {t('comparison.after')}
              <code>
                {previous} → {after}
              </code>
            </div>
          </div>
          <div className={styles.line}>
            <span className={styles.note}>{t('comparison.baselineAtSample')}</span>
            <code>{before}</code>
          </div>
        </>
      ) : (
        <>
          {at !== null && (
            <code>
              {probe.vary} = {at}
            </code>
          )}
          <div className={styles.pair}>
            <div>
              <span className={styles.note}>{t('comparison.before')}</span>
              <code>{before}</code>
            </div>
            <div>
              <span className={styles.note}>{t('comparison.after')}</span>
              <code>{after}</code>
            </div>
          </div>
        </>
      )}
    </div>
  )
}

function priority({ rule }: Result) {
  return rule.violations ? 0 : rule.incomplete ? 1 : 2
}

function RuleResult({ probe, rule }: Result) {
  const { t } = useTranslation()
  const { kind, limit, firstIncomplete } = rule
  return (
    <article className={`surface-panel ${styles.stack}`} data-testid="comparison-rule">
      <div className={styles.line}>
        <VerdictTag status={rule.violations ? 'FAIL' : rule.incomplete ? 'INCOMPLETE' : 'PASS'} />
        <strong>
          <bdi>{rule.field}</bdi>
        </strong>
        <span>
          {t(`comparison.rule.${kind}`)}
          {limit !== null && <bdi> ≤ {limit}</bdi>}
        </span>
      </div>
      <div className={`${styles.line} ${styles.note}`}>
        <bdi>{probe.id}</bdi>
        {probe.vary !== null && <bdi>{probe.vary}</bdi>}
        <span>{t('comparison.samples', { total: probe.samples })}</span>
        {rule.violations > 0 && (
          <span>{t('comparison.violations', { total: rule.violations })}</span>
        )}
        {rule.incomplete > 0 && (
          <span>{t('comparison.incomplete', { total: rule.incomplete })}</span>
        )}
      </div>
      <Counterexample probe={probe} rule={rule} />
      {firstIncomplete && (
        <p>
          {t('comparison.firstIncomplete', { sample: firstIncomplete.sample })} ·{' '}
          {t(`comparison.reason.${firstIncomplete.reason}`)}
        </p>
      )}
    </article>
  )
}

export function ContractReview({ contract }: { contract: AcceptanceContract | null }) {
  const { t } = useTranslation()
  const [page, setPage] = useState(1)
  const itemRender = usePaginationItemRender()
  if (!contract) return <p className={styles.note}>{t('comparison.noContract')}</p>
  const results = contract.probes
    .flatMap((probe) => probe.rules.map((rule) => ({ probe, rule })))
    .sort((a, b) => priority(a) - priority(b))
  return (
    <section className={styles.stack} data-testid="comparison-contract">
      <div className={styles.line}>
        <h3>{t('comparison.contract')}</h3>
        <VerdictTag status={contract.status} />
        <span>
          {t('comparison.ruleCounts', {
            passed: results.filter(({ rule }) => !rule.violations && !rule.incomplete).length,
            total: results.length,
          })}
        </span>
      </div>
      <p className={styles.note}>{t('comparison.independent')}</p>
      {results.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE).map(({ probe, rule }) => (
        <RuleResult
          key={JSON.stringify([probe.id, rule.kind, rule.field])}
          probe={probe}
          rule={rule}
        />
      ))}
      <Pagination
        simple={{ readOnly: true }}
        showSizeChanger={false}
        hideOnSinglePage
        current={page}
        onChange={setPage}
        itemRender={itemRender}
        pageSize={PAGE_SIZE}
        total={results.length}
      />
    </section>
  )
}
