import { Alert, Button, Space, Spin } from 'antd'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'

import { previewPublication, type PublicationPreview } from '@/operate/api/publishedVersions'
import { PinnedCalls } from '@/operate/components/PinnedCalls'
import styles from '@/operate/components/PublishedVersionReview.module.css'
import { LocalizedModal } from '@/shared/components/LocalizedModal'
import type { ProcessSummary } from '@/shared/contracts'

import { previewFailureFor, PublicationDiagnostics } from './PublicationDiagnostics'

type Check =
  | { draft: ProcessSummary; status: 'pending' }
  | { draft: ProcessSummary; status: 'complete'; preview: PublicationPreview }
  | { draft: ProcessSummary; status: 'failed'; error: unknown }

function CheckedArtifact({ preview }: { preview: PublicationPreview }) {
  const { t } = useTranslation()
  return (
    <>
      <Alert
        showIcon
        type={preview.alreadyPublished ? 'info' : 'success'}
        title={t(
          preview.alreadyPublished ? 'publicationCheck.existing' : 'publicationCheck.passed'
        )}
        description={t('publicationCheck.readiness')}
      />
      <dl className={styles.metadata}>
        <dt>
          {t(preview.alreadyPublished ? 'publicationCheck.saved' : 'publicationCheck.planned')}
        </dt>
        <dd>
          <code>{preview.version}</code>
        </dd>
        <dt>{t('publishedVersion.digest')}</dt>
        <dd>
          <code>{preview.artifactDigest}</code>
        </dd>
      </dl>
      {preview.callBindings.length ? (
        <PinnedCalls bindings={preview.callBindings} />
      ) : (
        <p>{t('publicationCheck.noBindings')}</p>
      )}
    </>
  )
}

function CheckDialog({
  result,
  close,
  reload,
}: {
  result: Check
  close: () => void
  reload: () => void
}) {
  const { t } = useTranslation()
  const { draft } = result
  return (
    <LocalizedModal
      open
      width={640}
      title={t('publicationCheck.title')}
      onCancel={close}
      footer={
        <Space wrap>
          {result.status === 'failed' && (
            <Button
              onClick={() => {
                close()
                reload()
              }}
            >
              {t('publicationCheck.reload')}
            </Button>
          )}
          <Button type="primary" onClick={close}>
            {t('publicationCheck.back')}
          </Button>
        </Space>
      }
    >
      <div className={styles.content}>
        <p>{t('publicationCheck.readOnly')}</p>
        <dl className={styles.metadata}>
          <dt>{t('process.code')}</dt>
          <dd>
            <code>{draft.code}</code>
          </dd>
          <dt>{t('publicationCheck.revision')}</dt>
          <dd>
            <code>{draft.revision}</code>
          </dd>
        </dl>
        {result.status === 'pending' && (
          <div role="status">
            <Spin size="small" /> {t('publicationCheck.pending')}
          </div>
        )}
        {result.status === 'complete' && <CheckedArtifact preview={result.preview} />}
        {result.status === 'failed' && (
          <Alert
            showIcon
            type="error"
            title={t('publicationCheck.failed')}
            description={
              <PublicationDiagnostics
                failure={previewFailureFor(result.error, draft.code, draft.revision, t)}
                modelType={draft.type}
              />
            }
          />
        )}
      </div>
    </LocalizedModal>
  )
}

export function usePublicationPreview(
  drafts: ProcessSummary[],
  publicationIntent: (code: string, revision: string) => { idempotencyKey: string },
  reload: () => void
) {
  const [result, setResult] = useState<Check>()
  const pending = useRef<AbortController | null>(null)
  const close = useCallback(() => {
    pending.current?.abort()
    setResult(undefined)
  }, [])
  useEffect(() => {
    setResult(undefined)
    return () => pending.current?.abort()
  }, [drafts])

  const check = useCallback(
    (draft: ProcessSummary) => {
      pending.current?.abort()
      const request = new AbortController()
      pending.current = request
      const { code, revision } = draft
      const { idempotencyKey } = publicationIntent(code, revision)
      setResult({ draft, status: 'pending' })
      void previewPublication(code, revision, idempotencyKey, request.signal).then(
        (preview) => {
          if (!request.signal.aborted) setResult({ draft, status: 'complete', preview })
        },
        (error: unknown) => {
          if (!request.signal.aborted) setResult({ draft, status: 'failed', error })
        }
      )
    },
    [publicationIntent]
  )

  // A filter or list refresh invalidates the selected row before effect cleanup.
  const dialog =
    result && drafts.includes(result.draft) ? (
      <CheckDialog result={result} close={close} reload={reload} />
    ) : null
  return { check, dialog }
}
