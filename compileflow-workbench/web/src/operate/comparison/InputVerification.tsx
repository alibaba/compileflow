import { Button, Typography } from 'antd'
import { useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import styles from '@/operate/components/PublishedVersionReview.module.css'

import type { ComparisonReport } from './report'

const limit = 1024 * 1024
type Status = 'idle' | 'reading' | 'match' | 'mismatch' | 'oversized' | 'error'

function FileCheck({ label, expected }: { label: string; expected: string }) {
  const { t } = useTranslation()
  const input = useRef<HTMLInputElement>(null)
  const latest = useRef(0)
  const [status, setStatus] = useState<Status>('idle')
  useEffect(
    () => () => {
      latest.current++
    },
    []
  )

  async function verify(file: File) {
    const request = ++latest.current
    if (file.size > limit) {
      setStatus('oversized')
      return
    }
    setStatus('reading')
    try {
      // Do not decode or re-serialize JSON. Even a change of line endings alters the digest.
      const bytes = await file.arrayBuffer()
      if (request !== latest.current) return
      if (bytes.byteLength !== file.size) throw new Error('Incomplete file read')
      const digest = await globalThis.crypto.subtle.digest('SHA-256', bytes)
      if (request !== latest.current) return
      const hex = Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join(
        ''
      )
      setStatus(hex === expected ? 'match' : 'mismatch')
    } catch {
      if (request === latest.current) setStatus('error')
    }
  }

  const tone =
    status === 'match'
      ? 'success'
      : status === 'idle' || status === 'reading'
        ? 'secondary'
        : 'danger'
  return (
    <div className={styles.line}>
      <input
        ref={input}
        type="file"
        hidden
        aria-label={label}
        accept=".json,application/json"
        onChange={(event) => {
          const file = event.currentTarget.files?.[0]
          event.currentTarget.value = ''
          if (file) void verify(file)
        }}
      />
      <Typography.Text role="status" type={tone}>
        {t(`comparison.verify.${status}`)}
      </Typography.Text>
      <Button size="small" onClick={() => input.current?.click()}>
        {label}
      </Button>
    </div>
  )
}

export function InputVerification({ report }: { report: ComparisonReport }) {
  const { t } = useTranslation()
  const available =
    window.isSecureContext &&
    ['https:', 'http:'].includes(window.location.protocol) &&
    typeof globalThis.crypto?.subtle?.digest === 'function'
  const { contract, casesSha256 } = report
  return (
    <div className={styles.stack}>
      <p className={styles.note}>
        {t(available ? 'comparison.verify.hint' : 'comparison.verify.unavailable')}
      </p>
      <div className={styles.pair}>
        {contract && (
          <div>
            {t('comparison.contract')}
            <code>{contract.sha256}</code>
            {available && (
              <FileCheck
                key={contract.sha256}
                label={t('comparison.verify.contract')}
                expected={contract.sha256}
              />
            )}
          </div>
        )}
        <div>
          {t('comparison.casesDigest')}
          <code>{casesSha256}</code>
          {available && (
            <FileCheck
              key={casesSha256}
              label={t('comparison.verify.cases')}
              expected={casesSha256}
            />
          )}
        </div>
      </div>
    </div>
  )
}
