import { Alert, Button, Modal, Spin } from 'antd'
import { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'

import {
  getPublishedProcessVersion,
  type PublishedProcessVersionDetail,
} from '@/operate/api/publishedVersions'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import { formatDateTime } from '@/shared/i18n/dateTime'
import { FlowPreview } from '@/shared/processes/presentation/FlowPreview'

import { PinnedCalls } from './PinnedCalls'
import styles from './PublishedVersionReview.module.css'

function VersionContents({ processCode, version }: { processCode: string; version: string }) {
  const { t } = useTranslation()
  const [detail, setDetail] = useState<PublishedProcessVersionDetail>()
  const [failed, setFailed] = useState(false)
  const [attempt, setAttempt] = useState(0)
  useEffect(() => {
    let active = true
    setDetail(undefined)
    setFailed(false)
    void getPublishedProcessVersion(processCode, version).then(
      (result) => {
        if (active) setDetail(result)
      },
      () => {
        if (active) setFailed(true)
      }
    )
    return () => {
      active = false
    }
  }, [processCode, version, attempt])

  if (failed) {
    return (
      <Alert
        type="error"
        showIcon
        title={t('publishedVersion.unavailable')}
        action={
          <Button onClick={() => setAttempt((value) => value + 1)}>{t('common.retry')}</Button>
        }
      />
    )
  }
  if (!detail)
    return (
      <div role="status">
        <Spin /> {t('common.loading')}
      </div>
    )
  const createdAt = formatDateTime(detail.createdAt)
  return (
    <div className={styles.content}>
      <p>{t('publishedVersion.immutable')}</p>
      <dl className={styles.metadata}>
        <dt>{t('deployment.wizard.processType')}</dt>
        <dd>{detail.modelType}</dd>
        <dt>{t('publishedVersion.digest')}</dt>
        <dd>
          <code>{detail.artifactDigest}</code>
        </dd>
        <dt>{t('publishedVersion.publishedAt')}</dt>
        <dd>{createdAt === '-' ? detail.createdAt : createdAt}</dd>
        <dt>{t('publishedVersion.publishedBy')}</dt>
        <dd>{detail.publishedBy}</dd>
        <dt>{t('publishedVersion.sourceRevision')}</dt>
        <dd>{detail.sourceRevision ?? t('publishedVersion.noSourceRevision')}</dd>
        {detail.changelog && (
          <>
            <dt>{t('publishedVersion.changelog')}</dt>
            <dd>{detail.changelog}</dd>
          </>
        )}
      </dl>
      <section aria-label={t('publishedVersion.topology')}>
        <h4>{t('publishedVersion.topology')}</h4>
        <FlowPreview xml={detail.xmlContent} modelType={detail.modelType} />
      </section>
      {detail.callBindings.length > 0 && <PinnedCalls bindings={detail.callBindings} />}
      <section>
        <h4>{t('publishedVersion.source')}</h4>
        <pre className={styles.source} tabIndex={0} aria-label={t('publishedVersion.source')}>
          <code>{detail.xmlContent}</code>
        </pre>
      </section>
    </div>
  )
}

export function PublishedVersionReviewButton({
  processCode,
  version,
}: {
  processCode: string
  version: string
}) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const mock = isOperateMockMode()
  return (
    <>
      <Button
        size="small"
        disabled={mock}
        title={mock ? t('publishedVersion.demoUnavailable') : undefined}
        onClick={() => setOpen(true)}
      >
        {t('publishedVersion.review')}
      </Button>
      {open && (
        <Modal
          open
          footer={null}
          width={900}
          onCancel={() => setOpen(false)}
          title={t('publishedVersion.title', { code: processCode, version })}
        >
          <VersionContents
            key={JSON.stringify([processCode, version])}
            processCode={processCode}
            version={version}
          />
        </Modal>
      )}
    </>
  )
}
