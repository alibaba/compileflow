import { FileSearchOutlined, SafetyOutlined } from '@ant-design/icons'
import { Alert, Button, Spin, Tag } from 'antd'
import { useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import styles from '@/operate/components/PublishedVersionReview.module.css'

import { CallCoverage } from './CallCoverage'
import { CaseResults } from './CaseResults'
import { ContractReview, VerdictTag } from './ContractReview'
import { InputVerification } from './InputVerification'
import { readComparisonReport, type ComparisonReport } from './report'

type ReadState =
  | { status: 'empty' | 'reading' }
  | { status: 'error'; reason: 'invalid' | 'size' }
  | { status: 'ready'; report: ComparisonReport; request: number }

function Overview({ report }: { report: ComparisonReport }) {
  const { t } = useTranslation()
  const { code, model, calls, beforeDigest, afterDigest } = report
  const metrics = [
    ['comparison.changedCalls', calls.filter((c) => c.status !== 'UNCHANGED').length],
    ['comparison.gaps', report.coverageGaps],
    ['comparison.changed', report.changed],
    ['comparison.checks', `${report.passed} / ${report.cases.length}`],
  ] as const
  return (
    <section className={styles.stack}>
      <div className={styles.line}>
        <Tag>{model}</Tag>
        <h3>
          <bdi>{code}</bdi>
        </h3>
        <VerdictTag overall status={report.verdict} />
      </div>
      <div className={styles.stack}>
        <details>
          <summary>
            {t('comparison.root')} ·{' '}
            {t(beforeDigest === afterDigest ? 'comparison.UNCHANGED' : 'comparison.CHANGED')}
          </summary>
          <div className={styles.pair}>
            <div>
              {t('comparison.before')}
              <code>{beforeDigest}</code>
            </div>
            <div>
              {t('comparison.after')}
              <code>{afterDigest}</code>
            </div>
          </div>
        </details>
        <details>
          <summary>{t('comparison.inputDigests')}</summary>
          <InputVerification report={report} />
        </details>
      </div>
      <dl className={styles.metrics}>
        {metrics.map(([label, value]) => (
          <div key={label}>
            <dt>{t(label)}</dt>
            <dd>{value}</dd>
          </div>
        ))}
      </dl>
      <div className={styles.line}>
        <Tag color={report.showValues ? 'warning' : 'default'}>
          {t(report.showValues ? 'comparison.visible' : 'comparison.hidden')}
        </Tag>
        <span className={styles.note}>{t('comparison.limits')}</span>
      </div>
    </section>
  )
}

function ReportContents({ report }: { report: ComparisonReport }) {
  const { t } = useTranslation()
  const [selected, setSelected] = useState<number>()
  const heading = useRef<HTMLHeadingElement>(null)
  function showCases(index?: number) {
    setSelected(index)
    heading.current?.focus({ preventScroll: true })
    heading.current?.scrollIntoView?.({ block: 'start' })
  }
  return (
    <>
      <Overview report={report} />
      <ContractReview contract={report.contract} />
      {report.calls.length > 0 && (
        <div className={styles.line}>
          <h3>
            {t('comparison.calls')} · {report.calls.length}
          </h3>
          <Button size="small" onClick={() => showCases()}>
            {t('comparison.toCases')}
          </Button>
        </div>
      )}
      <CallCoverage report={report} selected={selected} onSelect={showCases} />
      <h3 tabIndex={-1} ref={heading}>
        {t('comparison.cases', { total: report.cases.length })}
      </h3>
      <CaseResults
        key={selected ?? 'all'}
        report={report}
        selected={selected}
        clear={() => setSelected(undefined)}
      />
    </>
  )
}

/** No upload control, API client, or persistence. Closing the dialog discards the file. */
export default function ChangeReview() {
  const { t } = useTranslation()
  const input = useRef<HTMLInputElement>(null)
  const latest = useRef(0)
  const [state, setState] = useState<ReadState>({ status: 'empty' })
  useEffect(
    () => () => {
      latest.current++
    },
    []
  )
  async function read(file: File) {
    const request = ++latest.current
    setState({ status: 'reading' })
    try {
      const report = await readComparisonReport(file)
      if (latest.current === request) setState({ status: 'ready', report, request })
    } catch (error) {
      const reason = error instanceof Error && error.message === 'size' ? 'size' : 'invalid'
      if (latest.current === request) setState({ status: 'error', reason })
    }
  }
  const loaded = state.status === 'ready'
  const label = t(loaded || state.status === 'reading' ? 'comparison.replace' : 'comparison.choose')
  return (
    <div className={styles.review}>
      <div className={styles.line}>
        <span>
          <SafetyOutlined /> {t('comparison.local')}
        </span>
        <input
          ref={input}
          aria-label={label}
          type="file"
          hidden
          accept=".json,application/json"
          onChange={(event) => {
            const file = event.currentTarget.files?.[0]
            event.currentTarget.value = ''
            if (file) void read(file)
          }}
        />
        <Button
          type={loaded ? 'default' : 'primary'}
          icon={<FileSearchOutlined />}
          onClick={() => input.current?.click()}
        >
          {label}
        </Button>
      </div>
      {state.status === 'reading' && (
        <div role="status">
          <Spin size="small" /> {t('comparison.reading')}
        </div>
      )}
      {state.status === 'error' && (
        <Alert
          showIcon
          type="error"
          title={t('comparison.error')}
          description={t(`comparison.${state.reason}`)}
        />
      )}
      {state.status === 'ready' ? (
        <ReportContents key={state.request} report={state.report} />
      ) : (
        <section className={styles.panel}>
          <h3>{t('comparison.example')}</h3>
          <code>./cf compare --demo --json &gt; review.json</code>
          <p>{t('comparison.counterexample')}</p>
          <code>
            ./cf compare --demo --contract examples/flow-runner/compare/limits.json --json &gt;
            review-limits.json
          </code>
          <p>{t('comparison.actions')}</p>
        </section>
      )}
    </div>
  )
}
