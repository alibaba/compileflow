import {
  DislikeFilled,
  DislikeOutlined,
  HeartFilled,
  HeartOutlined,
  LikeFilled,
  LikeOutlined,
  ShareAltOutlined,
} from '@ant-design/icons'
import { App, Button, Space, Tooltip } from 'antd'
import React, { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'

import styles from './FeedbackActions.module.css'

interface FeedbackActionsProps {
  exampleId: string
  exampleTitle: string
}

type FeedbackKind = 'vote' | 'like' | 'dislike' | 'favorite'
type FeedbackVote = 'like' | 'dislike' | 'none'

function feedbackStorageKey(kind: FeedbackKind, exampleId: string): string {
  return `compileflow:feedback:${kind}:${encodeURIComponent(exampleId)}`
}

function readFeedbackVote(exampleId: string): FeedbackVote {
  try {
    const vote = localStorage.getItem(feedbackStorageKey('vote', exampleId))
    if (vote === 'like' || vote === 'dislike') return vote
    if (vote !== null) return 'none'

    // Read legacy selections without writing during initialization or tab sync.
    // Conflicting flags have no reliable order, so neither selection wins.
    const liked = localStorage.getItem(feedbackStorageKey('like', exampleId)) === 'true'
    const disliked = localStorage.getItem(feedbackStorageKey('dislike', exampleId)) === 'true'
    if (liked === disliked) return 'none'
    return liked ? 'like' : 'dislike'
  } catch {
    return 'none'
  }
}

function writeFeedbackVote(exampleId: string, vote: FeedbackVote): void {
  try {
    // One atomic value remains authoritative across interleaved tab writes.
    localStorage.setItem(feedbackStorageKey('vote', exampleId), vote)
    localStorage.removeItem(feedbackStorageKey('like', exampleId))
    localStorage.removeItem(feedbackStorageKey('dislike', exampleId))
  } catch {
    // The component keeps its selection when browser storage is unavailable.
  }
}

function readFavoriteState(exampleId: string): boolean {
  try {
    return localStorage.getItem(feedbackStorageKey('favorite', exampleId)) === 'true'
  } catch {
    return false
  }
}

function writeFavoriteState(exampleId: string, value: boolean): void {
  try {
    localStorage.setItem(feedbackStorageKey('favorite', exampleId), String(value))
  } catch {
    // Feedback remains available in component state when browser storage is unavailable.
  }
}

function feedbackStatusText({
  liked,
  disliked,
  favorited,
  t,
}: {
  liked: boolean
  disliked: boolean
  favorited: boolean
  t: ReturnType<typeof useTranslation>['t']
}): string {
  if (liked) return t('feedback.likeSuccess')
  if (disliked) return t('feedback.dislikeSuccess')
  if (favorited) return t('feedback.bookmarkAdded')
  return ''
}

const FeedbackActions: React.FC<FeedbackActionsProps> = ({ exampleId, exampleTitle }) => {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const [vote, setVote] = useState(() => readFeedbackVote(exampleId))
  const [favorited, setFavorited] = useState(() => readFavoriteState(exampleId))
  const liked = vote === 'like'
  const disliked = vote === 'dislike'

  useEffect(() => {
    const keys = new Set(
      (['vote', 'like', 'dislike', 'favorite'] as const).map((kind) =>
        feedbackStorageKey(kind, exampleId)
      )
    )
    const syncFeedback = (event: StorageEvent) => {
      if (event.key !== null && !keys.has(event.key)) return
      if (event.storageArea && event.storageArea !== localStorage) return
      setVote(readFeedbackVote(exampleId))
      setFavorited(readFavoriteState(exampleId))
    }
    window.addEventListener('storage', syncFeedback)
    return () => window.removeEventListener('storage', syncFeedback)
  }, [exampleId])

  const handleLike = () => {
    const newLiked = !liked
    const nextVote = newLiked ? 'like' : 'none'
    setVote(nextVote)
    writeFeedbackVote(exampleId, nextVote)
    message.success(newLiked ? t('feedback.likeSuccess') : t('feedback.likeCancelled'))
  }

  const handleDislike = () => {
    const newDisliked = !disliked
    const nextVote = newDisliked ? 'dislike' : 'none'
    setVote(nextVote)
    writeFeedbackVote(exampleId, nextVote)
    message.info(newDisliked ? t('feedback.dislikeSuccess') : t('feedback.dislikeCancelled'))
  }

  const handleFavorite = () => {
    const newFavorited = !favorited
    setFavorited(newFavorited)
    writeFavoriteState(exampleId, newFavorited)
    message.success(newFavorited ? t('feedback.bookmarkAdded') : t('feedback.bookmarkRemoved'))
  }

  const handleShare = async () => {
    const url = window.location.href
    if (navigator.share) {
      try {
        await navigator.share({ title: exampleTitle, text: `CompileFlow: ${exampleTitle}`, url })
        message.success(t('feedback.shareSuccess'))
      } catch (error) {
        if (!(error instanceof Error) || error.name !== 'AbortError') {
          await handleCopyLink(url)
        }
      }
    } else {
      await handleCopyLink(url)
    }
  }

  const handleCopyLink = async (url: string) => {
    try {
      await navigator.clipboard.writeText(url)
      message.success(t('feedback.linkCopied'))
    } catch {
      message.error(t('feedback.copyFailed'))
    }
  }

  const statusText = feedbackStatusText({ liked, disliked, favorited, t })

  return (
    <section className={styles.panel} aria-label={t('feedback.helpfulQuestion')}>
      <Space vertical size="middle" style={{ width: '100%' }}>
        <div>
          <span className={styles.sectionLabel}>{t('feedback.helpfulQuestion')}</span>
          <Space size="middle">
            <Tooltip title={t('feedback.helpful')}>
              <Button
                type={liked ? 'primary' : 'default'}
                icon={liked ? <LikeFilled /> : <LikeOutlined />}
                onClick={handleLike}
                aria-pressed={liked}
                aria-label={t('feedback.helpful')}
                className={styles.actionBtn}
              >
                {t('feedback.helpful')}
              </Button>
            </Tooltip>
            <Tooltip title={t('feedback.notHelpful')}>
              <Button
                danger={disliked}
                icon={disliked ? <DislikeFilled /> : <DislikeOutlined />}
                onClick={handleDislike}
                aria-pressed={disliked}
                aria-label={t('feedback.notHelpful')}
                className={styles.actionBtn}
              >
                {t('feedback.notHelpful')}
              </Button>
            </Tooltip>
          </Space>
        </div>

        <div className={styles.divider} />

        <div>
          <span className={styles.sectionLabel}>{t('feedback.quickActions')}</span>
          <Space size="small" wrap>
            <Tooltip title={t('feedback.bookmark')}>
              <Button
                icon={favorited ? <HeartFilled className={styles.favorited} /> : <HeartOutlined />}
                onClick={handleFavorite}
                aria-pressed={favorited}
                aria-label={t('feedback.bookmark')}
                className={favorited ? `${styles.iconBtn} ${styles.favorited}` : styles.iconBtn}
              >
                {t('feedback.bookmark')}
              </Button>
            </Tooltip>

            <Tooltip title={t('feedback.share')}>
              <Button
                icon={<ShareAltOutlined />}
                onClick={handleShare}
                aria-label={t('feedback.share')}
                className={styles.iconBtn}
              >
                {t('feedback.share')}
              </Button>
            </Tooltip>
          </Space>
        </div>

        {statusText && (
          <>
            <div className={styles.divider} />
            <span className={styles.statusNote}>{statusText}</span>
          </>
        )}
      </Space>
    </section>
  )
}

export default FeedbackActions
