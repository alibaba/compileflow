import type { ReactNode } from 'react'

import styles from './page.module.css'

export type PageAccent = 'learn' | 'build' | 'operate' | 'primary' | 'none'

const accentClassMap: Record<PageAccent, string> = {
  learn: styles.accentLearn,
  build: styles.accentBuild,
  operate: styles.accentOperate,
  primary: styles.accentPrimary,
  none: '',
}

export interface PageHeaderProps {
  title: string
  subtitle?: string
  eyebrow?: string
  actions?: ReactNode
  accent?: PageAccent
  compact?: boolean
  className?: string
}

export function PageHeader({
  title,
  subtitle,
  eyebrow,
  actions,
  accent = 'primary',
  compact = false,
  className,
}: PageHeaderProps) {
  return (
    <header
      className={[
        styles.pageHeader,
        accent !== 'none' ? accentClassMap[accent] : '',
        compact ? styles.pageHeaderCompact : '',
        className,
      ]
        .filter(Boolean)
        .join(' ')}
    >
      <div className={styles.pageHeaderContent}>
        {eyebrow && <span className={styles.pageHeaderEyebrow}>{eyebrow}</span>}
        <h1 className={styles.pageHeaderTitle}>{title}</h1>
        {subtitle && <p className={styles.pageHeaderSubtitle}>{subtitle}</p>}
      </div>
      {actions && <div className={styles.pageHeaderActions}>{actions}</div>}
    </header>
  )
}
