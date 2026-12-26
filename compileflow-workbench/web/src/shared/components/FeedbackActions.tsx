import { DislikeFilled, DislikeOutlined, LikeFilled, LikeOutlined } from '@ant-design/icons'
import { App, Button, Space, Tooltip } from 'antd'
import React, { useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'

import styles from './FeedbackActions.module.css'

interface FeedbackActionsProps {
  exampleId: string
}

type FeedbackKind = 'vote' | 'like' | 'dislike'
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

const FeedbackActions: React.FC<FeedbackActionsProps> = ({ exampleId }) => {
  const { message } = App.useApp()
  const { t } = useTranslation()
  const [vote, setVote] = useState(() => readFeedbackVote(exampleId))
  const liked = vote === 'like'
  const disliked = vote === 'dislike'

  useEffect(() => {
    const keys = new Set(
      (['vote', 'like', 'dislike'] as const).map((kind) => feedbackStorageKey(kind, exampleId))
    )
    const syncFeedback = (event: StorageEvent) => {
      if (event.key !== null && !keys.has(event.key)) return
      if (event.storageArea && event.storageArea !== localStorage) return
      setVote(readFeedbackVote(exampleId))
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

  const statusText = liked
    ? t('feedback.likeSuccess')
    : disliked
      ? t('feedback.dislikeSuccess')
      : ''
  return (
    <section className={styles.question} aria-label={t('feedback.helpfulQuestion')}>
      <span className={styles.sectionLabel}>{t('feedback.helpfulQuestion')}</span>
      <Space size="middle" wrap>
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

      {statusText && <span className={styles.statusNote}>{statusText}</span>}
    </section>
  )
}

export default FeedbackActions
