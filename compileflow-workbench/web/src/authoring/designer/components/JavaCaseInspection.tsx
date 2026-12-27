import { Button } from 'antd'
import { useLayoutEffect, useRef } from 'react'
import { useTranslation } from 'react-i18next'

import type { JavaCase } from './designerJavaExport'
import styles from './DesignerJavaGuide.module.css'
import type { JavaOutcome, JavaReport } from './designerJavaReport'

interface InspectionProps {
  entry: JavaCase
  result: JavaReport['results'][number]
  onClose: () => void
}

/** Show only the selected local case. The bound JUnit file carries no output values. */
export function JavaCaseInspection({ entry, result, onClose }: InspectionProps) {
  const { t } = useTranslation()
  const panel = useRef<HTMLElement>(null)
  useLayoutEffect(() => {
    panel.current?.focus({ preventScroll: true })
    panel.current?.scrollIntoView?.({ block: 'center' })
  }, [])
  const advice: Record<JavaOutcome, string> = {
    PASS: '',
    ENGINE_FAILED: t('standalone.designerJava.checkEngine'),
    EXECUTION_FAILED: t('standalone.designerJava.checkExecution'),
    PREFLIGHT_FAILED: t('standalone.designerJava.checkPreflight'),
    NOT_RUN: t('standalone.designerJava.checkPreflight'),
    TRIGGER: t('standalone.designerJava.checkTrigger'),
    INVALID_OUTPUT: t('standalone.designerJava.checkOutput'),
    OUTPUT_MISMATCH: t('standalone.designerJava.checkMismatch'),
  }
  const hints = new Set([advice[result.compiled], advice[result.interpreted]])
  return (
    <section className={styles.inspection} ref={panel} aria-label={entry.name} tabIndex={-1}>
      <div className={styles.reportSummary}>
        <strong>{entry.name}</strong>
        <Button size="small" onClick={onClose}>
          {t('common.close')}
        </Button>
      </div>
      {Array.from(hints, (hint) => hint && <p key={hint}>{hint}</p>)}
      {t('standalone.designerJava.savedInput')}
      <pre>{entry.input}</pre>
      {t('standalone.designerJava.expected')}
      <pre>{entry.expected}</pre>
    </section>
  )
}
