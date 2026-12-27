import { CheckCircleFilled, TrophyOutlined } from '@ant-design/icons'
import { Button, Progress } from 'antd'
import type React from 'react'
import { useTranslation } from 'react-i18next'

import { SemanticTag } from '@/shared/components/page'

import type { useLearningProgress } from '../hooks/useLearningProgress'

import styles from './LearningProgressCard.module.css'

interface LearningProgressCardProps {
  exampleId: string
  learningProgress: ReturnType<typeof useLearningProgress>
}

export const LearningProgressCard: React.FC<LearningProgressCardProps> = ({
  exampleId,
  learningProgress,
}) => {
  const { t } = useTranslation()
  const { isCompleted, markAsCompleted, progress, storage } = learningProgress

  const completed = isCompleted(exampleId)

  return (
    <section
      className={`${styles.panel} ${completed ? styles.panelCompleted : styles.panelActive}`}
    >
      <div className={styles.header}>
        <div className={styles.headerLeft}>
          <TrophyOutlined className={styles.trophy} />
          <h2 className={styles.title}>{t('learning.progress')}</h2>
        </div>
        {completed && (
          <SemanticTag kind="status-success">
            <CheckCircleFilled /> {t('learning.completed')}
          </SemanticTag>
        )}
      </div>

      <div>
        <div className={styles.progressRow}>
          <span className={styles.progressLabel}>{t('learning.totalProgress')}</span>
          <span className={styles.progressValue}>
            {progress ? `${progress.completed} / ${progress.total}` : '—'}
          </span>
        </div>
        {progress && (
          <Progress
            percent={progress.rate}
            strokeColor={{ '0%': 'var(--primary-500)', '100%': 'var(--success-main)' }}
            size="small"
          />
        )}
      </div>

      {storage !== 'available' && (
        <p role="status">
          {t(
            storage === 'unreadable' ? 'learning.progressUnreadable' : 'learning.progressTemporary'
          )}
        </p>
      )}

      {!completed && (
        <Button
          type="primary"
          block
          onClick={() => markAsCompleted(exampleId)}
          className={styles.completeBtn}
        >
          {t('learning.markComplete')}
        </Button>
      )}
    </section>
  )
}
