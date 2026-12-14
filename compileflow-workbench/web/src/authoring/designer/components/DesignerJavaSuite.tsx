import { DownloadOutlined, UploadOutlined } from '@ant-design/icons'
import { Alert, Button, Checkbox } from 'antd'
import { Fragment, type ReactNode, useLayoutEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import {
  downloadJavaCases,
  type JavaCaseSource,
  javaReportCommand,
  type JavaSuite,
} from './designerJavaExport'
import styles from './DesignerJavaGuide.module.css'
import { type JavaOutcome, type JavaReport, readJavaReport } from './designerJavaReport'
import { JavaCaseInspection } from './JavaCaseInspection'
import { JavaCommand } from './JavaCommand'

interface SuiteProps {
  xml: JavaCaseSource
  suite: JavaSuite | null
  onEdit: (index: number) => void
  onRemove: (index: number) => void
  children: ReactNode
}

type Download = ReturnType<typeof downloadJavaCases>
type ReportIssue = Exclude<Awaited<ReturnType<typeof readJavaReport>>, JavaReport>['issue']

interface ReportProps {
  xml: JavaCaseSource
  suite: JavaSuite
  onReport: (report: JavaReport | null) => void
}

function ReportPicker({ xml, suite, onReport }: ReportProps) {
  const { t } = useTranslation()
  const input = useRef<HTMLInputElement>(null)
  const request = useRef(0)
  const [loading, setLoading] = useState(false)
  const [issue, setIssue] = useState<ReportIssue | null>(null)
  useLayoutEffect(
    () => () => {
      request.current++
    },
    []
  )
  const load = async (file: File) => {
    const id = ++request.current
    onReport(null)
    setIssue(null)
    setLoading(true)
    try {
      const result = await readJavaReport(file, xml.source, suite)
      if (id !== request.current) return
      if ('issue' in result) setIssue(result.issue)
      else onReport(result)
    } catch {
      if (id === request.current) setIssue('invalidReport')
    } finally {
      if (id === request.current) setLoading(false)
    }
  }
  const message = {
    invalidReport: t('standalone.designerJava.invalidReport'),
    differentXml: t('standalone.designerJava.differentXml'),
    differentCases: t('standalone.designerJava.differentCases'),
    digestUnavailable: t('standalone.designerJava.digestUnavailable'),
  }
  return (
    <>
      <input
        ref={input}
        type="file"
        hidden
        aria-label={t('standalone.designerJava.importReport')}
        accept=".xml"
        onChange={(e) => {
          const file = e.currentTarget.files?.[0]
          e.currentTarget.value = ''
          if (file) void load(file)
        }}
      />
      <Button
        loading={loading}
        icon={<UploadOutlined aria-hidden />}
        onClick={() => input.current?.click()}
      >
        {t('standalone.designerJava.importReport')}
      </Button>
      {issue && <Alert type="error" showIcon title={message[issue]} />}
    </>
  )
}

function TestCommand({ download, ...props }: ReportProps & { download: Download }) {
  const { t } = useTranslation()
  const [bind, setBind] = useState(false)
  return (
    <>
      <p role="status">
        <code>{download.filename}</code> · {t('standalone.designerJava.casePaths')}
      </p>
      <Alert type="warning" showIcon title={t('standalone.designerJava.repeat')} />
      <Checkbox
        className={styles.reportChoice}
        checked={bind}
        onChange={(e) => {
          props.onReport(null)
          setBind(e.target.checked)
        }}
      >
        {t('standalone.designerJava.saveReport')}
      </Checkbox>
      {bind ? (
        <>
          <JavaCommand
            command={javaReportCommand(download)}
            label={t('standalone.designerJava.copyReport')}
          />
          <p>{t('standalone.designerJava.reportHint')}</p>
          <ReportPicker {...props} />
        </>
      ) : (
        <>
          <JavaCommand command={download.command} label={t('standalone.designerJava.copyTest')} />
          <p>{t('standalone.designerJava.testResult', { total: props.suite.cases.length })}</p>
        </>
      )}
    </>
  )
}

function CaseStatus({ compiled, interpreted }: JavaReport['results'][number]) {
  const { t } = useTranslation()
  const label: Record<JavaOutcome, string> = {
    PASS: t('standalone.designerJava.passed'),
    ENGINE_FAILED: t('standalone.designerJava.engineFailed'),
    EXECUTION_FAILED: t('standalone.designerJava.executionFailed'),
    PREFLIGHT_FAILED: t('standalone.designerJava.preflightFailed'),
    NOT_RUN: t('standalone.designerJava.notRun'),
    TRIGGER: t('standalone.designerJava.trigger'),
    INVALID_OUTPUT: t('standalone.designerJava.invalidOutput'),
    OUTPUT_MISMATCH: t('standalone.designerJava.outputMismatch'),
  }
  return (
    <div className={styles.caseModes}>
      <span className={compiled === 'PASS' ? styles.passed : styles.failed}>
        {t('standalone.designerJava.compiled', { result: label[compiled] })}
      </span>
      <span className={interpreted === 'PASS' ? styles.passed : styles.failed}>
        {t('standalone.designerJava.interpreted', { result: label[interpreted] })}
      </span>
    </div>
  )
}

function passed(result: JavaReport['results'][number]) {
  return result.compiled === 'PASS' && result.interpreted === 'PASS'
}

function CaseList({
  suite,
  onEdit,
  onRemove,
  report,
}: Pick<SuiteProps, 'onEdit' | 'onRemove'> & { suite: JavaSuite; report: JavaReport | null }) {
  const { t } = useTranslation()
  const [failedOnly, setFailedOnly] = useState(false)
  const [selected, setSelected] = useState<number | null>(null)
  const opener = useRef<HTMLElement | null>(null)
  const total = suite.cases.length
  const successful = report?.results.filter(passed).length ?? 0
  const summary = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    // The command can take a full mobile viewport. Reveal the results, not just the picker.
    if (!report) return
    summary.current?.focus({ preventScroll: true })
    summary.current?.scrollIntoView?.({ block: 'center' })
  }, [report])
  return (
    <div className={report ? styles.report : undefined}>
      {report && (
        <>
          <div className={styles.reportSummary} ref={summary} tabIndex={-1}>
            <strong role="status">
              {t('standalone.designerJava.summary', { successful, total })}
            </strong>
            {successful < total && (
              <Checkbox checked={failedOnly} onChange={(e) => setFailedOnly(e.target.checked)}>
                {t('standalone.designerJava.failedOnly')}
              </Checkbox>
            )}
          </div>
          {successful < total && <p>{t('standalone.designerJava.reviewFailure')}</p>}
        </>
      )}
      <ol className={styles.caseList}>
        {suite.cases.map((entry, index) => {
          const result = report?.results[index]
          if (result && failedOnly && successful < total && passed(result)) return null
          return (
            <li key={entry.name} value={index + 1}>
              <div className={styles.caseRow}>
                <span>{entry.name}</span>
                <Button size="small" type="link" onClick={() => onEdit(index)}>
                  {t('common.edit')}
                </Button>
                <Button size="small" type="link" danger onClick={() => onRemove(index)}>
                  {t('common.delete')}
                </Button>
              </div>
              {result && <CaseStatus {...result} />}
              {result && !passed(result) && (
                <Button
                  size="small"
                  type="link"
                  aria-expanded={selected === index}
                  onClick={(event) => {
                    opener.current = event.currentTarget
                    setSelected(selected === index ? null : index)
                  }}
                >
                  {t('standalone.designerJava.inspect')}
                </Button>
              )}
            </li>
          )
        })}
      </ol>
      {report && selected !== null && (
        <JavaCaseInspection
          key={selected}
          entry={suite.cases[selected]}
          result={report.results[selected]}
          onClose={() => {
            setSelected(null)
            opener.current?.focus()
          }}
        />
      )}
    </div>
  )
}

export function DesignerJavaSuite({ xml, suite, onEdit, onRemove, children }: SuiteProps) {
  const { t } = useTranslation()
  const [download, setDownload] = useState<Download | null>(null)
  const [failed, setFailed] = useState(false)
  const [report, setReport] = useState<JavaReport | null>(null)
  const start = () => {
    if (!suite || !('filename' in xml)) return
    setReport(null)
    try {
      setDownload(downloadJavaCases(xml, suite.file))
      setFailed(false)
    } catch {
      setDownload(null)
      setFailed(true)
    }
  }
  const list = suite && (
    <CaseList suite={suite} onEdit={onEdit} onRemove={onRemove} report={report} />
  )
  return (
    <>
      {!report && list}
      {/* Starting a fresh download also clears any previous append error or unfinished file read. */}
      <Fragment key={'inputs-' + (download?.filename ?? '')}>{children}</Fragment>
      {suite && !('filename' in xml) && (
        <ReportPicker xml={xml} suite={suite} onReport={setReport} />
      )}
      {suite && 'filename' in xml && (
        <Button
          icon={<DownloadOutlined aria-hidden />}
          onClick={start}
          type={download ? 'default' : 'primary'}
        >
          {t('standalone.designerJava.downloadCases')}
        </Button>
      )}
      {failed && (
        <Alert type="error" showIcon title={t('standalone.designerJava.downloadFailed')} />
      )}
      {suite && download && (
        <TestCommand
          key={download.filename}
          xml={xml}
          suite={suite}
          download={download}
          onReport={setReport}
        />
      )}
      {report && list}
    </>
  )
}
