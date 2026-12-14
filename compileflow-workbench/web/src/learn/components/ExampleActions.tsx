import { HeartFilled, HeartOutlined, ShareAltOutlined } from '@ant-design/icons'
import { Alert, App, Button, Space } from 'antd'
import { useMemo } from 'react'
import { useTranslation } from 'react-i18next'
import { Link } from 'react-router-dom'

import FeedbackActions from '@/shared/components/FeedbackActions'
import { createLearnExamplesPath } from '@/shared/navigation/routes'

import { setExampleBookmarked, useExampleBookmarks } from '../hooks/useExampleBookmarks'

import styles from './ExampleActions.module.css'

interface ExampleActionsProps {
  exampleId: string
  exampleTitle: string
}

export default function ExampleActions({ exampleId, exampleTitle }: ExampleActionsProps) {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const exampleIds = useMemo(() => [exampleId], [exampleId])
  const { bookmarkedIds, refresh } = useExampleBookmarks(exampleIds)
  const bookmarked = bookmarkedIds?.has(exampleId) ?? false

  const handleBookmark = () => {
    if (bookmarkedIds === null) return
    const nextBookmarked = !bookmarked
    if (!setExampleBookmarked(exampleId, nextBookmarked)) {
      message.error(t('exampleActions.bookmarkSaveFailed'))
      return
    }
    message.success(
      t(nextBookmarked ? 'exampleActions.bookmarkAdded' : 'exampleActions.bookmarkRemoved')
    )
  }

  const handleCopyLink = async (url: string) => {
    try {
      await navigator.clipboard.writeText(url)
      message.success(t('exampleActions.linkCopied'))
    } catch {
      message.error(t('exampleActions.copyFailed'))
    }
  }

  const handleShare = async () => {
    const url = window.location.href
    if (navigator.share) {
      try {
        await navigator.share({ title: exampleTitle, text: `CompileFlow: ${exampleTitle}`, url })
        message.success(t('exampleActions.shareSuccess'))
      } catch (error) {
        if (error && typeof error === 'object' && 'name' in error && error.name === 'AbortError') {
          return
        }
        await handleCopyLink(url)
      }
    } else {
      await handleCopyLink(url)
    }
  }

  return (
    <div className={styles.panel}>
      <FeedbackActions key={exampleId} exampleId={exampleId} />
      <section className={styles.actions} aria-label={t('exampleActions.title')}>
        <h3 className={styles.sectionTitle}>{t('exampleActions.title')}</h3>
        {bookmarkedIds === null && (
          <Alert
            type="warning"
            showIcon
            title={t('examples.bookmarksUnavailable')}
            action={<Button onClick={refresh}>{t('common.retry')}</Button>}
          />
        )}
        <Space size="small" wrap>
          <Button
            icon={bookmarked ? <HeartFilled /> : <HeartOutlined />}
            onClick={handleBookmark}
            disabled={bookmarkedIds === null}
            aria-pressed={bookmarkedIds === null ? undefined : bookmarked}
            aria-label={t('exampleActions.bookmark')}
            className={bookmarked ? styles.bookmarked : undefined}
          >
            {t('exampleActions.bookmark')}
          </Button>
          <Button
            icon={<ShareAltOutlined />}
            onClick={handleShare}
            aria-label={t('exampleActions.share')}
          >
            {t('exampleActions.share')}
          </Button>
          <Link to={createLearnExamplesPath({ bookmarked: '1' })} className={styles.bookmarksLink}>
            {t('exampleActions.viewBookmarks')}
          </Link>
        </Space>
      </section>
    </div>
  )
}
