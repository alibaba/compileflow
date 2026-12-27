import { Alert, Button, Checkbox, Input, Pagination, Tag } from 'antd'
import { useMemo, useState } from 'react'
import { useTranslation } from 'react-i18next'

import styles from '@/operate/components/PublishedVersionReview.module.css'
import { usePaginationItemRender } from '@/shared/hooks/usePaginationItemRender'

import type { ComparisonCall, ComparisonReport } from './report'

const PAGE_SIZE = 5
type Side = 'before' | 'after'

function countHits(report: ComparisonReport, side: 'beforeCalls' | 'afterCalls') {
  const hits = Array<number>(report.calls.length).fill(0)
  let verified = 0
  for (const sample of report.cases) {
    const path = sample[side]
    if (path === null) continue
    verified++
    for (const index of path) hits[index]++
  }
  return { hits, verified, unknown: report.cases.length - verified }
}

function indexCalls(report: ComparisonReport) {
  const before = countHits(report, 'beforeCalls')
  const after = countHits(report, 'afterCalls')
  return report.calls
    .map((call, index) => {
      const changed = call.status !== 'UNCHANGED'
      const gap =
        changed &&
        ((call.before !== null && !before.hits[index]) ||
          (call.after !== null && !after.hits[index]))
      return { call, index, gap, changed, before, after }
    })
    .sort((a, b) => Number(b.changed) - Number(a.changed))
}

type Site = ReturnType<typeof indexCalls>[number]

function CallSide({ site, side }: { site: Site; side: Side }) {
  const { t } = useTranslation()
  const { call, index } = site
  const { hits, verified, unknown } = site[side]
  const target = call[side]
  return (
    <div>
      <div className={styles.line}>
        <span className={styles.note}>{t(`comparison.${side}`)}</span>
        {target !== null && (
          <strong>
            {verified
              ? t('comparison.hits', { hits: hits[index], verified })
              : t('comparison.unverified')}
          </strong>
        )}
        {target !== null && verified > 0 && unknown > 0 && (
          <span className={styles.note}>{t('comparison.unknownPaths', { total: unknown })}</span>
        )}
      </div>
      {target === null ? (
        <span>{t('comparison.absent')}</span>
      ) : (
        <>
          <bdi>{target}</bdi>
          <code className={styles.note}>
            {side === 'before' ? call.beforeDigest : call.afterDigest}
          </code>
        </>
      )}
    </div>
  )
}

function CallName({ call }: { call: ComparisonCall }) {
  return (
    <bdi>
      {call.caller} · <strong>{call.nodeId}</strong>
    </bdi>
  )
}

export function CallCoverage({
  report,
  selected,
  onSelect,
}: {
  report: ComparisonReport
  selected?: number
  onSelect: (index: number) => void
}) {
  const { t } = useTranslation()
  const itemRender = usePaginationItemRender()
  const [query, setQuery] = useState('')
  const [gapsOnly, setGapsOnly] = useState(false)
  const [page, setPage] = useState(1)
  const sites = useMemo(() => indexCalls(report), [report])
  if (!sites.length) return <p className={styles.note}>{t('comparison.noCalls')}</p>
  const keyword = query.trim().toLowerCase()
  const matching = sites.filter(
    ({ call, gap }) =>
      (!gapsOnly || gap) &&
      (!keyword ||
        [call.caller, call.nodeId, call.before, call.after].some((value) =>
          value?.toLowerCase().includes(keyword)
        ))
  )
  return (
    <section className={styles.stack}>
      {report.coverageGaps > 0 && (
        <Alert
          showIcon
          type={report.requireCallCoverage ? 'error' : 'warning'}
          title={t(report.requireCallCoverage ? 'comparison.gateFailed' : 'comparison.gapsFound', {
            total: report.coverageGaps,
          })}
          description={t('comparison.gapExplanation')}
        />
      )}
      <p className={styles.note}>{t('comparison.evidence')}</p>
      {sites.length > PAGE_SIZE && (
        <div className={styles.line}>
          <Input
            aria-label={t('comparison.search')}
            placeholder={t('comparison.search')}
            value={query}
            onChange={(event) => {
              setQuery(event.target.value)
              setPage(1)
            }}
            allowClear
          />
          {report.coverageGaps > 0 && (
            <Checkbox
              checked={gapsOnly}
              onChange={(event) => {
                setGapsOnly(event.target.checked)
                setPage(1)
              }}
            >
              {t('comparison.onlyGaps')}
            </Checkbox>
          )}
        </div>
      )}
      {!matching.length && <p>{t('comparison.noMatch')}</p>}
      {matching.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE).map((site) => (
        <article className="surface-panel" data-testid="comparison-call" key={site.index}>
          <div className={styles.line}>
            <Tag color={site.changed ? 'processing' : 'default'}>
              {t(`comparison.${site.call.status}`)}
            </Tag>
            <CallName call={site.call} />
            {site.gap && <Tag color="warning">{t('comparison.gap')}</Tag>}
            <Button
              size="small"
              aria-pressed={selected === site.index}
              disabled={!site.before.hits[site.index] && !site.after.hits[site.index]}
              onClick={() => onSelect(site.index)}
            >
              {t('comparison.matching')}
            </Button>
          </div>
          <div className={styles.pair}>
            <CallSide site={site} side="before" />
            <CallSide site={site} side="after" />
          </div>
        </article>
      ))}
      <Pagination
        simple={{ readOnly: true }}
        showSizeChanger={false}
        hideOnSinglePage
        current={page}
        onChange={setPage}
        itemRender={itemRender}
        pageSize={PAGE_SIZE}
        total={matching.length}
      />
    </section>
  )
}
