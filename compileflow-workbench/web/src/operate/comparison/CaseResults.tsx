import { Button, Pagination, Tag } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'

import styles from '@/operate/components/PublishedVersionReview.module.css'
import { usePaginationItemRender } from '@/shared/hooks/usePaginationItemRender'

import type { ComparisonCase, ComparisonReport } from './report'

const PAGE_SIZE = 10
const filters = {
  all: () => true,
  changed: (item: ComparisonCase) => item.status === 'CHANGED',
  unexpected: (item: ComparisonCase) =>
    item.beforeStatus === 'OUTPUT_MISMATCH' || item.afterStatus === 'OUTPUT_MISMATCH',
  unverified: (item: ComparisonCase) => item.status === 'INCOMPLETE',
}
type Filter = keyof typeof filters

function FieldValue({ values, field }: { values: ComparisonCase['before']; field: string }) {
  const { t } = useTranslation()
  return values && Object.prototype.hasOwnProperty.call(values, field) ? (
    <code>{values[field]}</code>
  ) : (
    <em>{t('comparison.missing')}</em>
  )
}

function FieldChanges({ item }: { item: ComparisonCase }) {
  const { t } = useTranslation()
  const itemRender = usePaginationItemRender()
  const [page, setPage] = useState(1)
  const [open, setOpen] = useState(false)
  const label = t(open ? 'comparison.hideFields' : 'comparison.showFields')
  return (
    <>
      <Button
        type="link"
        size="small"
        aria-label={label}
        aria-expanded={open}
        onClick={() => setOpen(!open)}
      >
        {label} · {item.fields.length}
      </Button>
      {open && (
        <div className={styles.stack}>
          {item.fields.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE).map((key) => (
            <div key={key} className={styles.panel}>
              <code>{key.trim() === key && key ? key : JSON.stringify(key)}</code>
              {item.before && item.after && (
                <div className={styles.pair}>
                  <div>
                    <span className={styles.note}>{t('comparison.before')}</span>
                    <FieldValue field={key} values={item.before} />
                  </div>
                  <div>
                    <span className={styles.note}>{t('comparison.after')}</span>
                    <FieldValue field={key} values={item.after} />
                  </div>
                </div>
              )}
            </div>
          ))}
          <Pagination
            simple={{ readOnly: true }}
            showSizeChanger={false}
            hideOnSinglePage
            pageSize={PAGE_SIZE}
            itemRender={itemRender}
            current={page}
            onChange={setPage}
            total={item.fields.length}
          />
        </div>
      )}
    </>
  )
}

function visit(target: string | null, path: number[] | null, index: number) {
  if (target === null) return 'comparison.absent'
  if (path === null) return 'comparison.unverified'
  return path.includes(index) ? 'comparison.hit' : 'comparison.notHit'
}

function CaseCard({
  item,
  report,
  selected,
}: {
  item: ComparisonCase
  report: ComparisonReport
  selected?: number
}) {
  const { t } = useTranslation()
  return (
    <article data-testid="comparison-case" className="surface-panel">
      <div className={styles.line}>
        <strong>#{item.number}</strong>
        {item.name !== null && <bdi>{item.name}</bdi>}
        <Tag
          color={{ CHANGED: 'processing', UNCHANGED: 'default', INCOMPLETE: 'error' }[item.status]}
        >
          {t(`comparison.output.${item.status}`)}
        </Tag>
      </div>
      <div className={styles.pair}>
        {(['before', 'after'] as const).map((side) => {
          const status = item[`${side}Status`]
          return (
            <div key={side} className={styles.line}>
              <span className={styles.note}>{t(`comparison.${side}`)}</span>
              <Tag color={status === 'PASS' ? 'success' : 'error'}>{t(`comparison.${status}`)}</Tag>
              {selected !== undefined && (
                <strong>
                  {t(visit(report.calls[selected][side], item[`${side}Calls`], selected))}
                </strong>
              )}
            </div>
          )
        })}
      </div>
      {item.fields.length > 0 && <FieldChanges item={item} />}
    </article>
  )
}

export function CaseResults({
  report,
  selected,
  clear,
}: {
  report: ComparisonReport
  selected?: number
  clear: () => void
}) {
  const { t } = useTranslation()
  const itemRender = usePaginationItemRender()
  const [page, setPage] = useState(1)
  const [filter, setFilter] = useState<Filter>('all')
  const call = selected === undefined ? null : report.calls[selected]
  const visited =
    selected === undefined
      ? report.cases
      : report.cases.filter(
          (item) => item.beforeCalls?.includes(selected) || item.afterCalls?.includes(selected)
        )
  const matching = visited.filter(filters[filter])
  return (
    <section className={styles.stack}>
      {call && (
        <div className={styles.panel}>
          <div className={styles.line}>
            <bdi>
              {call.caller} · <strong>{call.nodeId}</strong>
            </bdi>
            <Button size="small" onClick={clear}>
              {t('comparison.clear')}
            </Button>
          </div>
          <p>{t('comparison.correlation')}</p>
        </div>
      )}
      <div className={styles.line}>
        {(Object.keys(filters) as Filter[]).map((key) => (
          <Button
            key={key}
            aria-label={t(`comparison.${key}`)}
            aria-pressed={filter === key}
            type={filter === key ? 'primary' : 'default'}
            onClick={() => {
              setFilter(key)
              setPage(1)
            }}
          >
            {t(`comparison.${key}`)} · {visited.filter(filters[key]).length}
          </Button>
        ))}
      </div>
      {!matching.length && <p role="status">{t('comparison.noMatch')}</p>}
      {matching.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE).map((item) => (
        <CaseCard key={item.number} item={item} report={report} selected={selected} />
      ))}
      <Pagination
        simple={{ readOnly: true }}
        showSizeChanger={false}
        hideOnSinglePage
        pageSize={PAGE_SIZE}
        itemRender={itemRender}
        current={page}
        onChange={setPage}
        total={matching.length}
      />
    </section>
  )
}
